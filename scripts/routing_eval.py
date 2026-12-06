#!/usr/bin/env python3
"""Routing eval for a Conduit gateway. Zero dependencies (Python 3.9+ stdlib).

Sends every labelled prompt to POST /admin/routing/classify. That endpoint runs the same classifier
that "auto" uses, and it calls no provider. The expected_tier field is never sent, so the answer key
cannot reach the classifier.

Reports accuracy and the reason for every case, so a reviewer can see why each tier was chosen.

Usage:
    python3 scripts/routing_eval.py --url http://localhost:8080 --admin-token demo-admin-token
    python3 scripts/routing_eval.py --url http://localhost:8080 --admin-token demo-admin-token \
        --file data/routing_eval.jsonl --file data/routing_heldout.jsonl --json-out docs/routing_eval_results.json

Exit code is 1 when accuracy is below --min-accuracy, and 2 when the gateway cannot be reached.
"""

import argparse
import json
import sys
import urllib.error
import urllib.request


def classify(base, token, prompt):
    req = urllib.request.Request(
        base.rstrip("/") + "/admin/routing/classify",
        data=json.dumps({"prompt": prompt}).encode(),
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {token}"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode())


def load_cases(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", required=True, help="gateway base URL")
    parser.add_argument("--admin-token", required=True, help="admin token (demo default: demo-admin-token)")
    parser.add_argument("--file", action="append", default=None,
                        help="a .jsonl eval file; repeat to combine files (default: data/routing_eval.jsonl)")
    parser.add_argument("--json-out", help="also write the full results to this JSON file")
    parser.add_argument("--min-accuracy", type=float, default=0.8, help="fail below this accuracy (default 0.8)")
    args = parser.parse_args()

    files = args.file or ["data/routing_eval.jsonl"]
    cases = [case for path in files for case in load_cases(path)]

    results = []
    try:
        for case in cases:
            decision = classify(args.url, args.admin_token, case["prompt"])
            results.append({
                "id": case["id"],
                "expected": case["expected_tier"],
                "actual": decision["tier"],
                "correct": decision["tier"] == case["expected_tier"],
                "reason": decision["reason"],
                "note": case.get("note", ""),
            })
    except urllib.error.HTTPError as e:
        print(f"Gateway refused the classify call: HTTP {e.code} {e.read().decode(errors='replace')}")
        sys.exit(2)
    except urllib.error.URLError as e:
        print(f"Cannot reach the gateway at {args.url}: {e.reason}")
        sys.exit(2)

    total = len(results)
    correct = sum(1 for r in results if r["correct"])
    accuracy = correct / total if total else 0.0

    print(f"{'id':10} {'expected':9} {'actual':9} {'ok':3} reason")
    for r in results:
        print(f"{r['id']:10} {r['expected']:9} {r['actual']:9} {'yes' if r['correct'] else 'NO':3} {r['reason']}")
    print(f"\nTotal {total}, correct {correct}, accuracy {accuracy:.2%}")

    summary = {"total": total, "correct": correct, "accuracy": round(accuracy, 4), "cases": results}
    if args.json_out:
        with open(args.json_out, "w", encoding="utf-8") as f:
            json.dump(summary, f, indent=2)
        print(f"Wrote {args.json_out}")

    sys.exit(0 if accuracy >= args.min_accuracy else 1)


if __name__ == "__main__":
    main()
