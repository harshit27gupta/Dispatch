"""Read-only perimeter and real worker recovery through a hosted-style gateway."""
import json
import urllib.error
import urllib.request

from compose_smoke import call, control, create, detail, running, wait_for

PUBLIC = "http://127.0.0.1:18080"


def public(path, method="GET", body=None, expected=200, headers=None):
    request = urllib.request.Request(
        PUBLIC + path,
        method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Content-Type": "application/json", **(headers or {})},
    )
    try:
        response = urllib.request.urlopen(request, timeout=5)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        assert response.status == expected, (method, path, response.status, raw)
        return raw


def main():
    wait_for("two online workers", lambda: call("/workers"),
             lambda workers: sum(w["status"] == "online" for w in workers) >= 2, 90)
    assert json.loads(public("/hosting-mode")) == {"readOnly": True}
    assert b"Dispatch" in public("/")
    assert b"normalizeSnapshot" in public("/api.mjs")
    initial_count = json.loads(public("/console"))["jobs"]["total"]

    for path in ("/jobs", "/schedules", "/workers/other/kill", "/jobs/1/cancel",
                 "/jobs/1/replay", "/jobs/1/demo-result", "/jobs/1/late-result/1"):
        public(path, "POST", {}, 403)
    for verb in ("PUT", "DELETE", "PATCH", "OPTIONS"):
        public("/jobs", verb, {}, 403)
    public("/actuator/env", expected=404)
    assert json.loads(public("/console"))["jobs"]["total"] == initial_count
    print("PASS public gateway denies all mutation methods and unlisted routes")

    job = create("Hosted recovery demonstration", crashes=2)
    old = running(job["id"])
    control(old["workerId"], "pause")
    new = wait_for("another worker reclaims the lease", lambda: detail(job["id"])["job"],
                   lambda j: j["state"] == "running" and j["leaseNumber"] > old["leaseNumber"])
    assert new["workerId"] != old["workerId"]
    assert call(f'/jobs/{job["id"]}/late-result/{old["leaseNumber"]}', "POST")["outcome"] == "REJECTED"
    call(f'/jobs/{job["id"]}/demo-result', "POST",
         {"leaseNumber": new["leaseNumber"], "succeeded": True}, 202)
    wait_for("job succeeded", lambda: detail(job["id"])["job"], lambda j: j["state"] == "succeeded")
    control(old["workerId"], "resume")
    observed = json.loads(public(f'/jobs/{job["id"]}'))
    assert observed["job"]["state"] == "succeeded"
    assert len(observed["attempts"]) == 2
    assert any(e["type"] == "result_rejected" for e in observed["events"])
    print("PASS private operator drove real recovery; public viewer reads two attempts and stale rejection")


if __name__ == "__main__":
    main()
