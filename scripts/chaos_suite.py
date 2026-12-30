#!/usr/bin/env python3
"""Chaos suite (Phase 7): runs the whole system under load and breaks it on purpose, then proves nothing was lost.

  docker compose -f infra/docker-compose.yml --profile chaos up -d        # + toxiproxy (obs profile optional)
  ./gradlew bootJar :services:mock-psp:installDist
  scripts/chaos_suite.py [--minutes 9]

Timeline (seconds after the simulator starts):
   90  Redis latency 150 ms (+/-50) for 60 s, via Toxiproxy (every Redis client goes through it)
  180  kill -9 dispatch-service; restarted 20 s later
  280  Kafka broker paused for 30 s (docker pause)
  380  PostgreSQL restarted (docker restart)
Afterwards the riders drain, payments settle, and the consistency checkers run. Pass = no stuck trips, no invariant
violations (scripts/check_dispatch_consistency.py and scripts/check_payments.py both CONSISTENT).

Only processes this script starts are stopped; local data (trips, payments, Redis) is reset first.
"""
import argparse, json, os, signal, subprocess, sys, tempfile, time, urllib.error, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SERVICES = ["user-service", "trip-service", "pricing-service", "payment-service", "api-gateway",
            "location-service", "realtime-gateway", "dispatch-service"]
PORTS = {"user-service": 8081, "trip-service": 8082, "pricing-service": 8087, "payment-service": 8089, "api-gateway": 8080,
         "location-service": 8084, "realtime-gateway": 8083, "dispatch-service": 8086}
TOXIPROXY = "http://localhost:8474"
LOGS = tempfile.mkdtemp(prefix="rd-chaos.")
processes = {}
timeline = []


def log(message):
    stamp = time.strftime("%H:%M:%S")
    timeline.append(f"{stamp} {message}")
    print(f"[chaos {stamp}] {message}", flush=True)


def http(method, url, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def sh(*cmd, check=True):
    return subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, check=check)


def env_for(service):
    env = dict(os.environ)
    env["JAVA_HOME"] = os.path.expanduser("~/.local/share/jdks/current")
    env["PATH"] = env["JAVA_HOME"] + "/bin:" + env["PATH"]
    env["REDIS_PORT"] = "26379"   # through Toxiproxy
    return env


def start(service):
    out = open(os.path.join(LOGS, f"{service}.log"), "a")
    if service == "mock-psp":
        cmd = [os.path.join(ROOT, "services/mock-psp/build/install/mock-psp/bin/mock-psp")]
    else:
        cmd = ["java", "-Xmx768m", "-jar", f"services/{service}/build/libs/{service}-0.1.0-SNAPSHOT.jar",
               "--spring.profiles.active=local"]
    processes[service] = subprocess.Popen(cmd, cwd=ROOT, env=env_for(service), stdout=out, stderr=subprocess.STDOUT)


def healthy(service):
    try:
        with urllib.request.urlopen(f"http://localhost:{PORTS[service]}/actuator/health", timeout=3) as r:
            return r.status == 200
    except Exception:
        return False


def wait_healthy(names, timeout=180):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if all(healthy(n) for n in names):
            return
        time.sleep(2)
    raise SystemExit(f"services not healthy: {[n for n in names if not healthy(n)]}")


def stop_all():
    for name, p in processes.items():
        if p.poll() is None:
            p.send_signal(signal.SIGTERM)
    for p in processes.values():
        try:
            p.wait(timeout=30)
        except subprocess.TimeoutExpired:
            p.kill()


def reset_data():
    sh("docker", "exec", "ride-dispatch-postgres-1", "psql", "-U", "trip_service", "-d", "trips_db", "-qc",
       "TRUNCATE trips, trip_transitions, idempotency_keys, outbox CASCADE;")
    sh("docker", "exec", "ride-dispatch-postgres-1", "psql", "-U", "payment_service", "-d", "payments_db", "-qc",
       "TRUNCATE payments, payment_attempts, processed_events, outbox CASCADE;", check=False)   # absent before first start
    sh("docker", "exec", "ride-dispatch-redis-1", "redis-cli", "FLUSHALL")


def configure_toxiproxy():
    http("DELETE", f"{TOXIPROXY}/proxies/redis")
    status, body = http("POST", f"{TOXIPROXY}/proxies", {"name": "redis", "listen": "0.0.0.0:26379", "upstream": "redis:6379"})
    if status not in (200, 201):
        raise SystemExit(f"toxiproxy: {status} {body}")


def redis_latency(seconds):
    http("POST", f"{TOXIPROXY}/proxies/redis/toxics",
         {"name": "latency", "type": "latency", "stream": "downstream", "attributes": {"latency": 150, "jitter": 50}})
    log("FAULT  Redis latency 150 ms (+/-50) on every Redis call")
    time.sleep(seconds)
    http("DELETE", f"{TOXIPROXY}/proxies/redis/toxics/latency")
    log("RESOLVED Redis latency removed")


def kill_dispatch(down_seconds):
    p = processes["dispatch-service"]
    p.kill()   # SIGKILL: no graceful shutdown, leases and in-flight steps are abandoned
    p.wait()
    log("FAULT  dispatch-service killed (SIGKILL)")
    time.sleep(down_seconds)
    start("dispatch-service")
    log("RESOLVED dispatch-service restarting")


def pause_kafka(seconds):
    sh("docker", "pause", "ride-dispatch-kafka-1")
    log("FAULT  Kafka broker paused")
    time.sleep(seconds)
    sh("docker", "unpause", "ride-dispatch-kafka-1")
    log("RESOLVED Kafka broker resumed")


def restart_postgres():
    log("FAULT  PostgreSQL restarting")
    sh("docker", "restart", "ride-dispatch-postgres-1")
    log("RESOLVED PostgreSQL back")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--minutes", type=int, default=9, help="simulator load duration")
    args = parser.parse_args()
    log(f"logs in {LOGS}")
    configure_toxiproxy()
    reset_data()
    try:
        start("mock-psp")
        start("user-service")
        wait_healthy(["user-service"])
        for s in SERVICES[1:]:
            start(s)
        wait_healthy(SERVICES)
        sh("docker", "exec", "ride-dispatch-postgres-1", "psql", "-U", "payment_service", "-d", "payments_db", "-qc",
           "TRUNCATE payments, payment_attempts, processed_events, outbox CASCADE;")
        http("POST", "http://localhost:8088/admin/reset")
        log("all services healthy (Redis via Toxiproxy)")

        sim_out = open(os.path.join(LOGS, "simulator.log"), "w")
        sim = subprocess.Popen(["java", "-Xmx1g", "-jar", "simulator/build/libs/simulator-0.1.0-SNAPSHOT.jar",
                                "--rd.simulator.drivers=300", "--rd.simulator.riders=150", "--rd.simulator.rider-mode=STEADY",
                                "--rd.simulator.mean-request-gap=2m", f"--rd.simulator.duration={args.minutes}m",
                                "--rd.simulator.drain-timeout=3m",
                                "--rd.simulator.area.min-lat=12.93", "--rd.simulator.area.max-lat=12.99",
                                "--rd.simulator.area.min-lng=77.57", "--rd.simulator.area.max-lng=77.63"],
                               cwd=ROOT, env=env_for("simulator"), stdout=sim_out, stderr=subprocess.STDOUT)
        processes["simulator"] = sim
        t0 = time.time()
        log("simulator started (300 drivers, 150 riders)")

        def at(second, action, *a):
            time.sleep(max(0, t0 + second - time.time()))
            action(*a)

        faults = [(90, redis_latency, 60), (180, kill_dispatch, 20), (280, pause_kafka, 30), (380, restart_postgres)]
        for second, action, *a in faults:
            at(second, action, *a)
            if action is kill_dispatch:
                wait_healthy(["dispatch-service"])
                log("dispatch-service healthy again")
        sim.wait()
        log("simulator finished (riders drained)")
        log("settling 120 s (payments, reconciler)")
        time.sleep(120)

        stats = [l for l in open(os.path.join(LOGS, "simulator.log")) if "final stats" in l]
        print("\n" + (stats[-1].split("final stats: ")[-1].strip() if stats else "no simulator stats"))
        dispatch = sh("python3", "scripts/check_dispatch_consistency.py", check=False)
        payments = sh("python3", "scripts/check_payments.py", check=False)
        print(dispatch.stdout)
        print(payments.stdout)
        if sim.returncode != 0:
            print(f"simulator exited with {sim.returncode} (see {LOGS}/simulator.log)")
        ok = sim.returncode == 0 and dispatch.returncode == 0 and payments.returncode == 0
        print("\nTimeline:\n  " + "\n  ".join(timeline))
        print("\nCHAOS SUITE " + ("PASSED" if ok else "FAILED"))
        return 0 if ok else 1
    finally:
        try:
            http("DELETE", f"{TOXIPROXY}/proxies/redis/toxics/latency")
        except urllib.error.URLError as e:
            print(f"warning: could not reach Toxiproxy to remove the latency toxic: {e}")
        sh("docker", "unpause", "ride-dispatch-kafka-1", check=False)
        stop_all()


if __name__ == "__main__":
    sys.exit(main())
