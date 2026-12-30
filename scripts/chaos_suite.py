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

Only processes this script starts are stopped (scripts/rdlocal.py); local data (trips, payments, Redis) is reset
first.
"""
import argparse, os, subprocess, sys, tempfile, time

import rdlocal
from rdlocal import KAFKA, POSTGRES, ROOT, sh

LOGS = tempfile.mkdtemp(prefix="rd-chaos.")
stack = rdlocal.Stack(LOGS, env={"REDIS_PORT": "26379"})   # every service reaches Redis through Toxiproxy
timeline = []


def log(message):
    stamp = time.strftime("%H:%M:%S")
    timeline.append(f"{stamp} {message}")
    print(f"[chaos {stamp}] {message}", flush=True)


def redis_latency(seconds):
    rdlocal.add_redis_latency(150, 50)
    log("FAULT  Redis latency 150 ms (+/-50) on every Redis call")
    time.sleep(seconds)
    rdlocal.remove_redis_latency()
    log("RESOLVED Redis latency removed")


def kill_dispatch(down_seconds):
    stack.kill("dispatch-service")   # leases and in-flight steps are abandoned
    log("FAULT  dispatch-service killed (SIGKILL)")
    time.sleep(down_seconds)
    stack.start("dispatch-service")
    log("RESOLVED dispatch-service restarting")


def pause_kafka(seconds):
    sh("docker", "pause", KAFKA)
    log("FAULT  Kafka broker paused")
    time.sleep(seconds)
    sh("docker", "unpause", KAFKA)
    log("RESOLVED Kafka broker resumed")


def restart_postgres():
    log("FAULT  PostgreSQL restarting")
    sh("docker", "restart", POSTGRES)
    log("RESOLVED PostgreSQL back")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--minutes", type=int, default=9, help="simulator load duration")
    args = parser.parse_args()
    log(f"logs in {LOGS}")
    rdlocal.configure_toxiproxy()
    rdlocal.reset_data()
    try:
        stack.start_all()
        rdlocal.reset_payments()
        log("all services healthy (Redis via Toxiproxy)")

        sim_out = open(os.path.join(LOGS, "simulator.log"), "w")
        sim = subprocess.Popen(["java", "-Xmx1g", "-jar", "simulator/build/libs/simulator-0.1.0-SNAPSHOT.jar",
                                "--rd.simulator.drivers=300", "--rd.simulator.riders=150", "--rd.simulator.rider-mode=STEADY",
                                "--rd.simulator.mean-request-gap=2m", f"--rd.simulator.duration={args.minutes}m",
                                "--rd.simulator.drain-timeout=3m",
                                "--rd.simulator.area.min-lat=12.93", "--rd.simulator.area.max-lat=12.99",
                                "--rd.simulator.area.min-lng=77.57", "--rd.simulator.area.max-lng=77.63"],
                               cwd=ROOT, env=rdlocal.java_env({"REDIS_PORT": "26379"}), stdout=sim_out, stderr=subprocess.STDOUT)
        stack.processes["simulator"] = sim
        t0 = time.time()
        log("simulator started (300 drivers, 150 riders)")

        def at(second, action, *a):
            time.sleep(max(0, t0 + second - time.time()))
            action(*a)

        faults = [(90, redis_latency, 60), (180, kill_dispatch, 20), (280, pause_kafka, 30), (380, restart_postgres)]
        for second, action, *a in faults:
            at(second, action, *a)
            if action is kill_dispatch:
                rdlocal.wait_healthy(["dispatch-service"])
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
        rdlocal.remove_redis_latency()
        sh("docker", "unpause", KAFKA, check=False)
        stack.stop_all()


if __name__ == "__main__":
    sys.exit(main())
