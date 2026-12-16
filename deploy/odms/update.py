"""Pull only ODMS demo images. Run in the existing Compose release directory."""
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess
import sys

SOURCES = {"api": "on-demand-monitoring-system", "web": "ondemand-monitoring-web"}
OVERRIDE = Path("compose.override.yaml")
PENDING = Path(".odms-pending")
MARKER = "# Managed by ODMS updater\n"
COMPOSE = ["docker", "compose", "-p", "odms", "-f", "compose.yaml"]
UP = ["up", "-d", "--no-deps", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "270"]


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def write(path, data):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(data)
    temporary.replace(path)


def override(images):
    lines = [MARKER + "services:"]
    for service, image in sorted(images.items()):
        if service not in SOURCES or not re.fullmatch(
                rf"ghcr[.]io/odms-sep490/odms-{service}@sha256:[0-9a-f]{{64}}", image):
            raise ValueError("Unexpected ODMS image")
        lines.extend([f"  {service}:", f"    image: {image}"])
        if service == "api":
            lines.extend(["    environment:", '      APP_DEVICE_BOOTSTRAP_ENABLED: "false"',
                          '      APP_CHECKLIST_BOOTSTRAP_ENABLED: "false"'])
        if service == "web":
            # Keep the server's nginx config, remove the old static directory bind.
            lines.extend(["    volumes: !override", "      - ./web.conf:/etc/nginx/conf.d/default.conf:ro"])
    return "\n".join(lines) + "\n" if images else ""


def current():
    text = OVERRIDE.read_text() if OVERRIDE.exists() else ""
    images = dict(re.findall(r"^  (api|web):\n    image: (.+)$", text, re.M))
    if text != override(images):
        raise ValueError("Refusing to overwrite an unmanaged Compose override")
    return images


def validate(service, metadata):
    labels = metadata["Config"]["Labels"] or {}
    if (metadata["Architecture"] != "arm64" or metadata["Os"] != "linux"
            or labels.get("org.opencontainers.image.source") != "https://github.com/odms-sep490/" + SOURCES[service]
            or not re.fullmatch("[0-9a-f]{40}", labels.get("org.opencontainers.image.revision", ""))):
        raise ValueError("Unexpected image architecture or source")


def ensure_image(service, image):
    """Validate a local digest or fetch that exact revision before changing Compose."""
    override({service: image})
    try:
        raw = run("docker", "image", "inspect", image)
    except subprocess.CalledProcessError:
        run("docker", "--config", "../ghcr", "pull", "--platform", "linux/arm64", image)
        raw = run("docker", "image", "inspect", image)
    metadata = json.loads(raw)[0]
    validate(service, metadata)
    if image not in metadata["RepoDigests"]:
        raise ValueError("Rollback digest mismatch")


def ensure_static_web():
    # The initial web deployment predates GHCR. Check its bind mount before switching.
    index = Path("web/index.html").read_text()
    asset = re.search(r"/assets/index-[a-zA-Z0-9_-]+[.]js", index)
    if not asset or not (Path("web") / asset[0][1:]).is_file():
        raise ValueError("Missing ODMS static web fallback")
    image = run(*COMPOSE, "config", "--images", "web")
    if not re.fullmatch(r"nginx@sha256:[0-9a-f]{64}", image):
        raise ValueError("Static web fallback must pin the nginx digest")
    try:
        run("docker", "image", "inspect", image)
    except subprocess.CalledProcessError:
        run("docker", "pull", "--platform", "linux/arm64", image)


def apply(service, images):
    if service not in SOURCES:
        raise ValueError("Invalid service")
    config = override(images)
    if service in images:
        ensure_image(service, images[service])
    elif service == "web":
        ensure_static_web()
    args = COMPOSE.copy()
    if config:
        write(OVERRIDE, config)
        args.extend(["-f", str(OVERRIDE)])
    else:
        OVERRIDE.unlink(missing_ok=True)
    run(*args, "config", "--quiet")
    run(*args, *UP, service)
    url = {"api": "18082/api/auth/csrf", "web": "18083/"}[service]
    run("curl", "-fsS", "--max-time", "10", "-o", "/dev/null", "http://127.0.0.1:" + url)


def recover():
    state = json.loads(PENDING.read_text())
    print("Restoring", state["service"], flush=True)
    apply(state["service"], state["previous"])
    service = state["service"]
    if "backup" in state:
        write(Path(".odms-previous-" + service), json.dumps(state["backup"]))
    if state.get("manual"):
        if not state["paused"]:
            Path(".odms-paused").unlink(missing_ok=True)
    else:
        write(Path(".odms-rejected-" + service), state["candidate"])
    PENDING.unlink()


def switch(service, old, new, manual=False):
    backup = Path(".odms-previous-" + service)
    paused = Path(".odms-paused")
    state = dict(service=service, previous=old, candidate=new.get(service),
                 manual=manual, paused=paused.exists())
    if backup.exists():
        state["backup"] = json.loads(backup.read_text())
    if service in old:
        ensure_image(service, old[service])
    if manual and service in new:
        ensure_image(service, new[service])
    if service == "web" and service not in old:
        ensure_static_web()
    write(PENDING, json.dumps(state))
    try:
        if manual:
            paused.touch()
        apply(service, new)
        write(backup, json.dumps(old.get(service)))
        PENDING.unlink()
    except Exception:
        recover()
        raise


def update(service):
    repo = "ghcr.io/odms-sep490/odms-" + service
    tag = repo + ":main"
    run("docker", "--config", "../ghcr", "pull", "--platform", "linux/arm64", tag)
    metadata = json.loads(run("docker", "image", "inspect", tag))[0]
    validate(service, metadata)
    image = next(d for d in metadata["RepoDigests"] if d.startswith(repo + "@sha256:"))
    old = current()
    rejected = Path(".odms-rejected-" + service)
    if image == old.get(service) or (rejected.exists() and rejected.read_text() == image):
        return
    new = {**old, service: image}
    override(new)
    for name in ("db", service):
        if not run(*COMPOSE, "ps", "--status", "running", "-q", name):
            raise RuntimeError(f"ODMS {name} is not running")
    switch(service, old, new)
    print("Updated", service, image, flush=True)


def rollback(service):
    if service not in SOURCES:
        raise ValueError("Invalid service")
    old = current()
    images = old.copy()
    previous = json.loads(Path(".odms-previous-" + service).read_text())
    if previous is None:
        images.pop(service, None)
    else:
        images[service] = previous
    if images == old:
        raise ValueError("No different rollback revision")
    switch(service, old, images, manual=True)


def main():
    os.umask(0o077)
    with open(".odms-update.lock", "a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        current()
        if PENDING.exists():
            recover()
            return
        if len(sys.argv) != 1:
            if len(sys.argv) != 3 or sys.argv[1] != "rollback":
                raise SystemExit("Usage: update.py [rollback api|web]")
            rollback(sys.argv[2])
            return
        if Path(".odms-paused").exists():
            return
        failed = []
        for service in SOURCES:
            try:
                update(service)
            except Exception as error:
                print(service, error, file=sys.stderr)
                failed.append(service)
                if PENDING.exists():
                    break
        if failed:
            raise SystemExit("Failed: " + ", ".join(failed))


if __name__ == "__main__":
    main()
