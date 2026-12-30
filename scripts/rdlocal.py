"""Shared helpers for scripts that run the whole system locally (chaos suite, performance runs).

Starts the services from their boot jars (./gradlew bootJar :services:mock-psp:installDist) against the Compose
infrastructure, and stops only the processes it started. Local development data only.
"""
import json, os, signal, subprocess, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA_HOME = os.path.expanduser("~/.local/share/jdks/current")
SERVICES = ["user-service", "trip-service", "pricing-service", "payment-service", "api-gateway",
            "location-service", "realtime-gateway", "dispatch-service"]
PORTS = {"user-service": 8081, "trip-service": 8082, "pricing-service": 8087, "payment-service": 8089, "api-gateway": 8080,
         "location-service": 8084, "realtime-gateway": 8083, "dispatch-service": 8086}
TOXIPROXY = "http://localhost:8474"
PROMETHEUS = "http://localhost:9090"
POSTGRES = "ride-dispatch-postgres-1"
REDIS = "ride-dispatch-redis-1"
KAFKA = "ride-dispatch-kafka-1"


def http(method, url, body=None, timeout=10):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def sh(*cmd, check=True):
    return subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, check=check)


def java_env(extra=None):
    env = dict(os.environ)
    env["JAVA_HOME"] = JAVA_HOME
    env["PATH"] = JAVA_HOME + "/bin:" + env["PATH"]
    env.update(extra or {})
    return env


class Stack:
    """The services of one run. {@code env} applies to every service (e.g. REDIS_PORT), {@code jvm} to every JVM."""

    def __init__(self, logs, env=None, heap="768m", jvm=()):
        self.logs, self.env, self.heap, self.jvm = logs, dict(env or {}), heap, list(jvm)
        self.processes = {}

    def start(self, service, heap=None, args=()):
        out = open(os.path.join(self.logs, f"{service}.log"), "a")
        if service == "mock-psp":
            cmd = [os.path.join(ROOT, "services/mock-psp/build/install/mock-psp/bin/mock-psp")]
        else:
            cmd = ["java", f"-Xmx{heap or self.heap}", *self.jvm, "-jar",
                   f"services/{service}/build/libs/{service}-0.1.0-SNAPSHOT.jar", "--spring.profiles.active=local", *args]
        self.processes[service] = subprocess.Popen(cmd, cwd=ROOT, env=java_env(self.env), stdout=out, stderr=subprocess.STDOUT)
        return self.processes[service]

    def start_all(self, heaps=None):
        heaps = heaps or {}
        self.start("mock-psp")
        self.start("user-service", heaps.get("user-service"))
        wait_healthy(["user-service"])   # every other service fetches its JWKS / service token from it
        for s in SERVICES[1:]:
            self.start(s, heaps.get(s))
        wait_healthy(SERVICES)

    def pid(self, service):
        return self.processes[service].pid

    def kill(self, service):
        p = self.processes[service]
        p.kill()   # SIGKILL: no graceful shutdown
        p.wait()

    def stop_all(self):
        for p in self.processes.values():
            if p.poll() is None:
                p.send_signal(signal.SIGTERM)
        for p in self.processes.values():
            try:
                p.wait(timeout=30)
            except subprocess.TimeoutExpired:
                p.kill()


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


_TRUNCATE_PAYMENTS = "TRUNCATE payments, payment_attempts, processed_events, outbox CASCADE;"


def reset_data():
    """Before starting services: trips, payments (absent before payment-service's first start) and Redis. Doing
    payments here too keeps a starting payment-service from acting on a previous run's intents."""
    sh("docker", "exec", POSTGRES, "psql", "-U", "trip_service", "-d", "trips_db", "-qc",
       "TRUNCATE trips, trip_transitions, idempotency_keys, outbox CASCADE;")
    sh("docker", "exec", POSTGRES, "psql", "-U", "payment_service", "-d", "payments_db", "-qc", _TRUNCATE_PAYMENTS,
       check=False)
    sh("docker", "exec", REDIS, "redis-cli", "FLUSHALL")


def reset_payments():
    """After the services started (the tables now exist for sure): payments again, and the provider's ledger."""
    sh("docker", "exec", POSTGRES, "psql", "-U", "payment_service", "-d", "payments_db", "-qc", _TRUNCATE_PAYMENTS)
    http("POST", "http://localhost:8088/admin/reset")


def configure_toxiproxy():
    """(Re)creates the redis proxy: localhost:26379 -> redis:6379, no toxics."""
    http("DELETE", f"{TOXIPROXY}/proxies/redis")
    status, body = http("POST", f"{TOXIPROXY}/proxies", {"name": "redis", "listen": "0.0.0.0:26379", "upstream": "redis:6379"})
    if status not in (200, 201):
        raise SystemExit(f"toxiproxy: {status} {body}")


def add_redis_latency(latency_ms, jitter_ms=0):
    status, body = http("POST", f"{TOXIPROXY}/proxies/redis/toxics",
                        {"name": "latency", "type": "latency", "stream": "downstream",
                         "attributes": {"latency": latency_ms, "jitter": jitter_ms}})
    if status not in (200, 201):
        raise SystemExit(f"toxiproxy: {status} {body}")


def remove_redis_latency():
    try:
        http("DELETE", f"{TOXIPROXY}/proxies/redis/toxics/latency")
    except urllib.error.URLError as e:
        print(f"warning: could not reach Toxiproxy to remove the latency toxic: {e}")


def prom(expr, at=None):
    """Instant query; returns [(labels, float)]."""
    params = {"query": expr}
    if at is not None:
        params["time"] = at
    with urllib.request.urlopen(f"{PROMETHEUS}/api/v1/query?" + urllib.parse.urlencode(params), timeout=30) as r:
        result = json.load(r)["data"]["result"]
    return [(s["metric"], float(s["value"][1])) for s in result]


def prom_scalar(expr, at=None):
    values = [v for _, v in prom(expr, at) if v == v]   # drop NaN
    return values[0] if values else None
