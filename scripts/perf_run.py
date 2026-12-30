#!/usr/bin/env python3
"""Performance run (Phase 8): starts the system, drives one Gatling scenario, and reports what the system did during
the steady-state window, from Prometheus, Redis and Gatling's own statistics.

  docker compose -f infra/docker-compose.yml --profile obs --profile chaos up -d
  ./gradlew bootJar :services:mock-psp:installDist :load-tests:compileJava

  scripts/perf_run.py provision --drivers 13125 --riders 1200   # once: creates the accounts

  # location ingest: 13,125 drivers x 1 ping / 1.05 s = 12.5k pings/s
  scripts/perf_run.py ingest --drivers 13125 --label baseline
  scripts/perf_run.py ingest --drivers 13125 --redis-latency-ms 1 --label baseline-1ms

  # ride requests: 1,200 riders x 1 ride / 10 s = 120 rides/s, against 2,000 simulator drivers
  scripts/perf_run.py rides --riders 1200 --sim-drivers 2000 --label baseline

Options: --duration/--ramp (s), --pace (ms), --jfr location-service,realtime-gateway (60 s profile mid-window),
--heap 768m, --service-arg location-service=--spring.kafka.listener.concurrency=6 (repeatable).
Writes <logs>/result.json; only processes this script starts are stopped. Local development data is reset.
"""
import argparse, glob, json, os, re, subprocess, sys, tempfile, threading, time

import rdlocal
from rdlocal import REDIS, ROOT, prom_scalar, sh

CORES = os.cpu_count()


def redis_stats():
    """Command call counts/usec and Redis CPU seconds, for deltas over the window."""
    info = sh("docker", "exec", REDIS, "redis-cli", "INFO", "all").stdout
    commands, cpu = {}, 0.0
    for line in info.splitlines():
        m = re.match(r"cmdstat_(\w+):calls=(\d+),usec=(\d+)", line)
        if m:
            commands[m.group(1)] = (int(m.group(2)), int(m.group(3)))
        elif line.startswith(("used_cpu_sys:", "used_cpu_user:")):
            cpu += float(line.split(":")[1])
    return commands, cpu


def quantiles(bucket_metric, selector, window, end):
    out = {}
    for q in (0.5, 0.95, 0.99):
        out[f"p{int(q * 100)}"] = prom_scalar(
            f"histogram_quantile({q}, sum by (le) (increase({bucket_metric}{{{selector}}}[{window}s])))", end)
    return out


def rate(expr_counter, window, end):
    v = prom_scalar(f"sum(increase({expr_counter}[{window}s]))", end)
    return None if v is None else v / window


def cpu_cores(service, window, end):
    v = prom_scalar(f'sum(rate(process_cpu_time_ns_total{{application="{service}"}}[{window}s])) / 1e9', end)
    if v is None:
        v = prom_scalar(f'avg_over_time(process_cpu_usage{{application="{service}"}}[{window}s])', end)
        v = None if v is None else v * CORES
    return v


def gatling_stats(since):
    """Per-request statistics from the newest Gatling report written after {@code since}, parsed from the HTML
    statistics table (Gatling 3.17 no longer writes a JSON copy). Times are milliseconds."""
    reports = [d for d in glob.glob(os.path.join(ROOT, "load-tests/build/reports/gatling/*")) if os.path.getmtime(d) >= since]
    if not reports:
        return None, {}
    report = max(reports, key=os.path.getmtime)
    page = open(os.path.join(report, "index.html"), encoding="utf-8").read()
    headers = dict(re.findall(r'<th id="col-(\d+)"[^>]*><span>([^<]+)</span>', page))
    wanted = {"Total": "count", "KO": "ko", "50th pct": "p50", "95th pct": "p95", "99th pct": "p99", "Max": "max", "Cnt/s": "per_s"}
    out = {}
    for row in re.split(r"<tr[ >]", page)[1:]:
        name = re.search(r'class="ellipsed-name">([^<]+)</span>', row)
        if not name:
            continue
        stats = {}
        for col, value in re.findall(r'<td class="value [^"]*col-(\d+)">([^<]*)</td>', row):
            key = wanted.get(headers.get(col, ""))
            if key:
                stats[key] = float(value.replace(",", "")) if value.strip() not in ("", "-") else None
        if stats:
            out[name.group(1)] = stats
    return report, out


def provision(args):
    """Creates the load-test accounts (once; existing ones answer 409) with only the services signup needs."""
    logs = tempfile.mkdtemp(prefix="rd-perf-provision.")
    stack = rdlocal.Stack(logs)
    try:
        stack.start("user-service")
        rdlocal.wait_healthy(["user-service"])
        stack.start("api-gateway")
        rdlocal.wait_healthy(["api-gateway"])
        out = open(os.path.join(logs, "gatling.log"), "w")
        code = subprocess.call([os.path.join(ROOT, "gradlew"), "-q", ":load-tests:gatlingRun", "--console=plain",
                                "-Psimulation=AccountsSimulation", f"-Pdrivers={args.drivers}", f"-Priders={args.riders}"],
                               cwd=ROOT, env=rdlocal.java_env(), stdout=out, stderr=subprocess.STDOUT)
        print(f"[perf] provisioning {'done' if code == 0 else 'FAILED'} (see {logs}/gatling.log)")
        return code
    finally:
        stack.stop_all()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("scenario", choices=["provision", "ingest", "rides"])
    parser.add_argument("--label", default="run")
    parser.add_argument("--drivers", type=int, default=2000, help="ingest: Gatling drivers")
    parser.add_argument("--riders", type=int, default=600, help="rides: Gatling riders")
    parser.add_argument("--sim-drivers", type=int, default=2000, help="rides: simulator drivers answering offers")
    parser.add_argument("--duration", type=int, default=300)
    parser.add_argument("--ramp", type=int, default=None)
    parser.add_argument("--pace", type=int, default=None, help="ms between pings (ingest) or rides (rides)")
    parser.add_argument("--redis-latency-ms", type=int, default=0, help="route Redis through Toxiproxy with this latency")
    parser.add_argument("--jfr", default="", help="comma-separated services to profile for 60 s mid-window")
    parser.add_argument("--heap", default="768m")
    parser.add_argument("--service-arg", action="append", default=[], help="service=--spring.property=value")
    args = parser.parse_args()
    if args.scenario == "provision":
        return provision(args)
    ramp = args.ramp if args.ramp is not None else (120 if args.scenario == "ingest" else 60)
    if args.duration < ramp + 90:
        raise SystemExit("duration must exceed ramp by at least 90 s (the steady window lies between them)")

    logs = tempfile.mkdtemp(prefix=f"rd-perf-{args.label}.")
    print(f"[perf] logs in {logs}", flush=True)
    env = {"REDIS_PORT": "26379"} if args.redis_latency_ms else {}
    stack = rdlocal.Stack(logs, env=env, heap=args.heap)
    service_args = {}
    for spec in args.service_arg:
        service, _, value = spec.partition("=")
        service_args.setdefault(service, []).append(value)

    rdlocal.configure_toxiproxy()
    rdlocal.reset_data()
    result = {"label": args.label, "scenario": args.scenario, "args": vars(args), "cores": CORES}
    try:
        stack.start("mock-psp")
        stack.start("user-service", args=service_args.get("user-service", ()))
        rdlocal.wait_healthy(["user-service"])
        for s in rdlocal.SERVICES[1:]:
            stack.start(s, args=service_args.get(s, ()))
        rdlocal.wait_healthy(rdlocal.SERVICES)
        rdlocal.reset_payments()
        if args.redis_latency_ms:
            rdlocal.add_redis_latency(args.redis_latency_ms)
        print(f"[perf] services healthy{' (Redis +%d ms via Toxiproxy)' % args.redis_latency_ms if args.redis_latency_ms else ''}",
              flush=True)

        if args.scenario == "rides":
            sim_out = open(os.path.join(logs, "simulator.log"), "w")
            sim_minutes = (ramp + args.duration) // 60 + 4
            stack.processes["simulator"] = subprocess.Popen(
                ["java", "-Xmx2g", "-jar", "simulator/build/libs/simulator-0.1.0-SNAPSHOT.jar",
                 f"--rd.simulator.drivers={args.sim_drivers}", "--rd.simulator.riders=0",
                 f"--rd.simulator.duration={sim_minutes}m", "--rd.simulator.accept-probability=1.0",
                 "--rd.simulator.area.min-lat=12.93", "--rd.simulator.area.max-lat=12.99",
                 "--rd.simulator.area.min-lng=77.57", "--rd.simulator.area.max-lng=77.63"],
                cwd=ROOT, env=rdlocal.java_env(env), stdout=sim_out, stderr=subprocess.STDOUT)
            deadline = time.time() + 600
            while time.time() < deadline:
                online = prom_scalar('sum(location_drivers_available)') or 0
                if online >= args.sim_drivers * 0.95:
                    break
                time.sleep(10)
            print(f"[perf] simulator drivers available: {online:.0f}", flush=True)

        gradle = [os.path.join(ROOT, "gradlew"), "-q", ":load-tests:gatlingRun", "--console=plain",
                  f"-Psimulation={'DriverPingSimulation' if args.scenario == 'ingest' else 'RideRequestSimulation'}",
                  f"-Pramp={ramp}", f"-Pduration={args.duration}"]
        gradle.append(f"-Pdrivers={args.drivers}" if args.scenario == "ingest" else f"-Priders={args.riders}")
        if args.pace:
            gradle.append(f"-Ppace={args.pace}")
        gatling_out = open(os.path.join(logs, "gatling.log"), "w")
        launched = time.time()
        gatling = subprocess.Popen(gradle, cwd=ROOT, env=rdlocal.java_env(), stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT, text=True)
        stack.processes["gatling"] = gatling
        started = threading.Event()
        t0 = [None]

        def pump():
            for line in gatling.stdout:
                gatling_out.write(line)
                gatling_out.flush()
                elapsed = re.search(r"(\d+)s elapsed", line)   # Gatling's console report, every 5 s
                if t0[0] is None and elapsed:
                    t0[0] = time.time() - int(elapsed.group(1))
                    started.set()

        threading.Thread(target=pump, daemon=True).start()
        if not started.wait(180):
            raise SystemExit(f"Gatling did not start (see {logs}/gatling.log)")
        window_start = t0[0] + ramp + 20
        window_end = t0[0] + args.duration - 10
        window = int(window_end - window_start)
        print(f"[perf] Gatling started; steady window {time.strftime('%H:%M:%S', time.localtime(window_start))}"
              f"-{time.strftime('%H:%M:%S', time.localtime(window_end))} ({window} s)", flush=True)

        time.sleep(max(0, window_start - time.time()))
        redis_before = redis_stats()
        jfr = [s for s in args.jfr.split(",") if s]
        if jfr:
            time.sleep(max(0, (window - 60) / 2))
            for s in jfr:
                sh("jcmd", str(stack.pid(s)), "JFR.start", "name=perf", "settings=profile", "duration=60s",
                   f"filename={logs}/{s}.jfr")
            print(f"[perf] JFR started on {', '.join(jfr)}", flush=True)
        time.sleep(max(0, window_end - time.time()))
        redis_after = redis_stats()
        gatling.wait()
        time.sleep(16)   # one more scrape so the window's last samples are in Prometheus

        end = window_end
        cmds_before, cpu_before = redis_before
        cmds_after, cpu_after = redis_after
        redis_cmds = {}
        for name, (calls, usec) in cmds_after.items():
            c0, u0 = cmds_before.get(name, (0, 0))
            if calls - c0 > window:   # more than 1/s
                redis_cmds[name] = {"per_s": round((calls - c0) / window), "usec_per_call": round((usec - u0) / max(1, calls - c0), 1)}
        result["window_s"] = window
        result["redis"] = {"cpu_cores": round((cpu_after - cpu_before) / window, 2), "commands": redis_cmds}
        result["cpu_cores"] = {s: round(v, 2) for s in rdlocal.SERVICES if (v := cpu_cores(s, window, end)) is not None}

        if args.scenario == "ingest":
            result["pings_published_per_s"] = rate('rd_ws_pings_total{outcome="published"}', window, end)
            result["pings_throttled_per_s"] = rate('rd_ws_pings_total{outcome="throttled"}', window, end)
            result["pings_applied_per_s"] = rate('location_pings_total{outcome="applied"}', window, end)
            result["pings_by_outcome_per_s"] = {o: rate(f'location_pings_total{{outcome="{o}"}}', window, end)
                                                for o in ("applied", "superseded", "out_of_order", "too_old", "not_online")}
            result["ingest_lag_s"] = quantiles("location_ingest_lag_seconds_bucket", "", window, end)
            result["producer"] = {k: prom_scalar(f'avg_over_time(kafka_producer_{k}{{application="realtime-gateway"}}[{window}s])', end)
                                  for k in ("batch_size_avg", "records_per_request_avg", "compression_rate_avg", "request_rate")}
            result["consumer_lag_max"] = prom_scalar(
                f'max_over_time(max(kafka_consumer_fetch_manager_records_lag_max{{application="location-service"}})[{window}s:15s])', end)
        else:
            result["rides_requested_per_s"] = rate(
                'http_server_requests_seconds_count{application="trip-service",uri="/api/v1/rides",method="POST",status="202"}', window, end)
            result["time_to_first_offer_s"] = quantiles("dispatch_time_to_first_offer_seconds_bucket", "", window, end)
            result["outbox_lag_max_s"] = prom_scalar(f"max_over_time(max(rd_outbox_lag_seconds)[{window}s:15s])", end)
            result["hikari"] = {s: {"pending_max": prom_scalar(f'max_over_time(hikaricp_connections_pending{{application="{s}"}}[{window}s])', end),
                                    "acquire_max_ms": (lambda v: None if v is None else round(v * 1000, 1))(
                                        prom_scalar(f'max_over_time(hikaricp_connections_acquire_seconds_max{{application="{s}"}}[{window}s])', end))}
                                for s in ("trip-service", "payment-service", "user-service")}
        report, stats = gatling_stats(launched)
        result["gatling_report"] = report
        result["gatling"] = stats
        json.dump(result, open(os.path.join(logs, "result.json"), "w"), indent=2)
        print(json.dumps(result, indent=2))
        return 0 if gatling.returncode == 0 else 1
    finally:
        rdlocal.remove_redis_latency()
        stack.stop_all()


if __name__ == "__main__":
    sys.exit(main())
