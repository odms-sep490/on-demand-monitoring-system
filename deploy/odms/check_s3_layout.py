"""Read-only S3 rollout check. Run with operator credentials, never with browser tokens."""
import argparse
import json
import subprocess


def verify(config, bucket, owner):
    dev = bucket.endswith("-dev")
    queue = f"arn:aws:sqs:ap-southeast-1:{owner}:odms-flow4-media-events" + ("-dev" if dev else "")
    roots = ["drone-media/"] if dev else ["drone-media/", "odms-server-demo/"]
    expected = {root + suffix for root in roots for suffix in ("missions/", "staging/missions/")}
    seen = set()
    for rule in config.get("QueueConfigurations", []):
        filters = rule.get("Filter", {}).get("Key", {}).get("FilterRules", [])
        if rule["QueueArn"] != queue or rule["Events"] != ["s3:ObjectCreated:*"]:
            raise ValueError(f"{bucket}: review queue or events for {rule['Id']}")
        if len(filters) != 1 or filters[0]["Name"].lower() != "prefix":
            raise ValueError(f"{bucket}: invalid filter for {rule['Id']}")
        prefix = filters[0]["Value"]
        if prefix in seen:
            raise ValueError(f"{bucket}: duplicate prefix {prefix}")
        seen.add(prefix)
    if seen != expected or set(config) != {"QueueConfigurations"}:
        raise ValueError(f"{bucket}: review notification drift {seen ^ expected}, {list(config)}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--owner", required=True, help="Expected AWS account ID")
    args = parser.parse_args()
    if not args.owner.isdecimal() or len(args.owner) != 12:
        parser.error("Expected a 12 digit AWS account ID")
    for bucket in ("odms-monitoring-media-dev", "odms-monitoring-media"):
        raw = subprocess.check_output([
            "aws", "s3api", "get-bucket-notification-configuration", "--bucket", bucket,
            "--expected-bucket-owner", args.owner, "--region", "ap-southeast-1", "--output", "json",
        ])
        verify(json.loads(raw), bucket, args.owner)
        print(bucket, "OK")


if __name__ == "__main__":
    main()
