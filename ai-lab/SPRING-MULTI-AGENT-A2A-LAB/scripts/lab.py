#!/usr/bin/env python3
"""Run three separate JVMs. Standard library only; no Docker, database or model is needed in demo mode."""
import argparse
import json
import pathlib
import socket
import subprocess
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))  # local requests should not use a corporate proxy

def request(url, body=None, headers=None, timeout=5):
    data = None if body is None else json.dumps(body).encode()
    hdr = {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(url, data=data, headers=hdr)
    try:
        with HTTP.open(req, timeout=timeout) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        return error.code, json.load(error)

def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]

class Cluster:
    def __init__(self, ports=None, mode="demo", model="qwen3:8b", faults=True):
        self.ports = ports or [8080, 8081, 8082]
        self.mode, self.model, self.faults = mode, model, faults
        self.processes, self.logs = [], []
        self.urls = dict(zip(["coordinator", "delivery", "refund"], [f"http://127.0.0.1:{p}" for p in self.ports]))

    def __enter__(self):
        jar = ROOT / "target/spring-a2a-orchestration-lab-1.0.0.jar"
        if not jar.exists():
            raise SystemExit("Build first: ./mvnw clean verify")
        runtime = ROOT / ".runtime"
        runtime.mkdir(exist_ok=True)
        try:
            for role, port in zip(["coordinator", "delivery", "refund"], self.ports):
                log = (runtime / f"{role}-{port}.log").open("w")
                self.logs.append(log)
                args = ["java", "-Xms64m", "-Xmx256m", "-jar", str(jar), f"--server.port={port}", f"--lab.role={role}",
                        f"--lab.public-url={self.urls[role]}", f"--lab.delivery-url={self.urls['delivery']}",
                        f"--lab.refund-url={self.urls['refund']}", f"--lab.mode={self.mode}", f"--lab.model={self.model}",
                        f"--lab.demo-faults={str(self.faults).lower()}", f"--lab.run-timeout-ms={60000 if self.mode=='ollama' else 2500}"]
                self.processes.append(subprocess.Popen(args, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT))
            end = time.monotonic() + 45
            for role, process in zip(self.urls, self.processes):
                while True:
                    if process.poll() is not None:
                        raise RuntimeError(f"{role} stopped. See .runtime/{role}-{self.ports[list(self.urls).index(role)]}.log")
                    try:
                        status, health = request(self.urls[role] + "/health", timeout=1)
                        if status == 200 and health["role"] == role:
                            break
                    except (OSError, ValueError):
                        pass
                    if time.monotonic() > end:
                        raise RuntimeError(f"{role} did not start in time")
                    time.sleep(0.2)
            return self
        except BaseException:
            self.__exit__(None, None, None)
            raise

    def __exit__(self, *_):
        for process in self.processes:
            if process.poll() is None:
                process.terminate()
        for process in self.processes:
            try:
                process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=3)
        for log in self.logs:
            log.close()

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=["demo", "ollama"], default="demo")
    parser.add_argument("--model", default="qwen3:8b")
    parser.add_argument("--no-faults", action="store_true")
    args = parser.parse_args()
    try:
        with Cluster(mode=args.mode, model=args.model, faults=not args.no_faults) as cluster:
            print(json.dumps(cluster.urls, indent=2), flush=True)
            print("Ready. Open another terminal for examples/requests.http or curl. Ctrl+C stops all three processes.", flush=True)
            while all(p.poll() is None for p in cluster.processes):
                time.sleep(0.5)
    except KeyboardInterrupt:
        print("Stopped.")
