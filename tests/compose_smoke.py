"""End-to-end checks using the real API, PostgreSQL and independent workers."""
import json
import subprocess
import time
import urllib.error
import urllib.request

BASE = "http://127.0.0.1:8080"


def call(path, method="GET", body=None, expected=200):
    payload = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(BASE + path, data=payload, method=method,
                                     headers={"Content-Type": "application/json"})
    try:
        response = urllib.request.urlopen(request, timeout=5)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        assert response.status == expected, (path, response.status, raw)
        return json.loads(raw) if raw else None


def wait_for(description, fetch, predicate, timeout=40):
    end = time.monotonic() + timeout
    last = None
    while time.monotonic() < end:
        try:
            last = fetch()
            if predicate(last):
                return last
        except (OSError, urllib.error.URLError):
            pass
        time.sleep(0.25)
    raise AssertionError(f"Timed out: {description}; last={last}")


def detail(job_id):
    return call(f"/jobs/{job_id}")


def create(name, failures=2, crashes=2, **payload):
    return call("/jobs", "POST", {
        "name": name, "queue": "smoke", "payload": {"manual": True, **payload},
        "priority": 3, "maxFailures": failures, "maxCrashes": crashes
    }, 201)


def running(job_id):
    return wait_for("job running", lambda: detail(job_id)["job"],
                    lambda job: job["state"] == "running")


def control(worker, action):
    call(f"/workers/{worker}/{action}", "POST", expected=202)


def main():
    wait_for("two real workers available", lambda: call("/workers"),
             lambda workers: sum(w["status"] == "online" for w in workers) >= 2, 90)

    submitted = create("pause-before-expiry")
    claimed = running(submitted["id"])
    control(claimed["workerId"], "pause")
    assert detail(claimed["id"])["job"]["state"] == "running"
    assert call(f'/jobs/{claimed["id"]}/late-result/{claimed["leaseNumber"]}', "POST")["outcome"] == "ACCEPTED"
    assert call(f'/jobs/{claimed["id"]}/late-result/{claimed["leaseNumber"]}', "POST")["outcome"] == "REJECTED"
    control(claimed["workerId"], "resume")
    print("PASS pause retained lease; delayed packet accepted once then rejected")

    old = running(create("pause-reassign-cancel")["id"])
    control(old["workerId"], "pause")
    new = wait_for("reassigned to another worker", lambda: detail(old["id"])["job"],
                   lambda job: job["state"] == "running" and
                   job["leaseNumber"] > old["leaseNumber"])
    assert new["workerId"] != old["workerId"]
    assert call(f'/jobs/{old["id"]}/late-result/{old["leaseNumber"]}', "POST")["outcome"] == "REJECTED"
    call(f'/jobs/{new["id"]}/cancel', "POST")
    wait_for("worker acknowledges cancellation", lambda: detail(new["id"])["job"],
             lambda job: job["state"] == "cancelled")
    assert call(f'/jobs/{old["id"]}/late-result/{old["leaseNumber"]}', "POST")["outcome"] == "REJECTED"
    control(old["workerId"], "resume")
    print("PASS lease expiry reassigns; stale packet rejected after reassignment and cancellation")

    old = running(create("physical-process-crash", crashes=3)["id"])
    containers = subprocess.check_output(["docker", "compose", "ps", "-q", "worker"], text=True).splitlines()
    target = None
    for container in containers:
        logs = subprocess.run(["docker", "logs", container], capture_output=True, text=True, check=True)
        if old["workerId"] in logs.stdout + logs.stderr:
            target = container
            break
    assert target, "Cannot identify the worker process by its registered ID"
    subprocess.run(["docker", "kill", target], check=True, capture_output=True)
    new = wait_for("physical crash reassigns job", lambda: detail(old["id"])["job"],
                   lambda job: job["state"] == "running" and job["leaseNumber"] > old["leaseNumber"])
    assert new["workerId"] != old["workerId"] and new["crashCount"] == 1
    call(f'/jobs/{new["id"]}/demo-result', "POST",
         {"leaseNumber": new["leaseNumber"], "succeeded": True}, 202)
    wait_for("recovered job succeeds", lambda: detail(new["id"])["job"],
             lambda job: job["state"] == "succeeded")
    print("PASS real Docker worker process killed; another worker recovered its lease")

    dead = running(create("replay-guard", failures=1)["id"])
    call(f'/jobs/{dead["id"]}/demo-result', "POST",
         {"leaseNumber": dead["leaseNumber"], "succeeded": False}, 202)
    wait_for("failure becomes dead", lambda: detail(dead["id"])["job"], lambda j: j["state"] == "dead")
    replay = call(f'/jobs/{dead["id"]}/replay', "POST", expected=201)
    conflict = call(f'/jobs/{dead["id"]}/replay', "POST", expected=409)
    assert conflict["activeJobId"] == replay["id"]
    call(f'/jobs/{replay["id"]}/cancel', "POST")
    wait_for("cancel replay", lambda: detail(replay["id"])["job"], lambda j: j["state"] == "cancelled")
    next_replay = call(f'/jobs/{dead["id"]}/replay', "POST", expected=201)
    assert next_replay["id"] != replay["id"]
    call(f'/jobs/{next_replay["id"]}/cancel', "POST")
    wait_for("cancel second replay", lambda: detail(next_replay["id"])["job"], lambda j: j["state"] == "cancelled")
    print("PASS dead-letter replay rejects a second active replay")

    schedule = call("/schedules", "POST", {
        "name": "periodic-smoke", "queue": "smoke", "payload": {"durationSeconds": 2},
        "priority": 2, "intervalSeconds": 1, "runs": 2, "maxFailures": 1, "maxCrashes": 1
    }, 201)
    occurrences = wait_for("two recurring occurrences succeed", lambda: [
        j for j in call("/console")["jobs"]["jobs"] if j["scheduleId"] == schedule["id"]
    ], lambda jobs: len(jobs) == 2 and all(j["state"] == "succeeded" for j in jobs))
    assert len({j["plannedAt"] for j in occurrences}) == 2
    print("PASS two distinct planned occurrences executed by the remaining worker")


if __name__ == "__main__":
    main()
