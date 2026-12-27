from __future__ import annotations

import os
import threading
import time
import uuid
from dataclasses import dataclass

from flask import Flask, jsonify, render_template, request

app = Flask(__name__)
lock = threading.Lock()


@dataclass
class Agent:
    id: str
    hostname: str
    user: str
    os: str
    ip: str
    first_seen: float
    last_seen: float


@dataclass
class Task:
    task_id: str
    cmd: str
    args: str
    created_at: float


@dataclass
class Result:
    task_id: str
    cmd: str
    ok: bool
    output: str
    finished_at: float


agents: dict[str, Agent] = {}
queues: dict[str, list[Task]] = {}
results: dict[str, list[Result]] = {}
MAX_RESULTS = 200


def now() -> float:
    return time.time()


def get_queue(agent_id: str) -> list[Task]:
    if agent_id not in queues:
        queues[agent_id] = []
    return queues[agent_id]


def get_results(agent_id: str) -> list[Result]:
    if agent_id not in results:
        results[agent_id] = []
    return results[agent_id]


@app.get("/")
def index():
    return render_template("index.html")


@app.post("/api/agent/register")
def register_agent():
    data = request.get_json(silent=True) or {}
    agent_id = str(data.get("id", "")).strip()
    if not agent_id:
        return jsonify({"error": "missing id"}), 400
    hostname = str(data.get("hostname", "unknown"))
    user = str(data.get("user", "unknown"))
    os_name = str(data.get("os", "unknown"))
    ip = request.headers.get("X-Forwarded-For", request.remote_addr or "unknown")
    ts = now()
    with lock:
        existing = agents.get(agent_id)
        if existing:
            existing.hostname = hostname
            existing.user = user
            existing.os = os_name
            existing.ip = ip
            existing.last_seen = ts
        else:
            agents[agent_id] = Agent(
                id=agent_id,
                hostname=hostname,
                user=user,
                os=os_name,
                ip=ip,
                first_seen=ts,
                last_seen=ts,
            )
            get_queue(agent_id)
            get_results(agent_id)
    return jsonify({"ok": True, "id": agent_id})


@app.get("/api/agent/<agent_id>/tasks")
def poll_tasks(agent_id: str):
    with lock:
        agent = agents.get(agent_id)
        if not agent:
            return jsonify({"error": "unknown agent"}), 404
        agent.last_seen = now()
        q = get_queue(agent_id)
        tasks = [{"task_id": t.task_id, "cmd": t.cmd, "args": t.args} for t in q]
        q.clear()
    return jsonify({"tasks": tasks})


@app.post("/api/agent/<agent_id>/result")
def post_result(agent_id: str):
    data = request.get_json(silent=True) or {}
    task_id = str(data.get("task_id", ""))
    cmd = str(data.get("cmd", ""))
    ok = bool(data.get("ok", False))
    output = str(data.get("output", ""))
    with lock:
        agent = agents.get(agent_id)
        if not agent:
            return jsonify({"error": "unknown agent"}), 404
        agent.last_seen = now()
        res = get_results(agent_id)
        res.append(Result(task_id=task_id, cmd=cmd, ok=ok, output=output, finished_at=now()))
        if len(res) > MAX_RESULTS:
            del res[: len(res) - MAX_RESULTS]
    return jsonify({"ok": True})


@app.get("/api/agents")
def list_agents():
    ts = now()
    with lock:
        items = []
        for a in agents.values():
            items.append(
                {
                    "id": a.id,
                    "hostname": a.hostname,
                    "user": a.user,
                    "os": a.os,
                    "ip": a.ip,
                    "first_seen": a.first_seen,
                    "last_seen": a.last_seen,
                    "online": (ts - a.last_seen) < 30,
                    "pending": len(get_queue(a.id)),
                }
            )
    items.sort(key=lambda x: x["last_seen"], reverse=True)
    return jsonify({"agents": items})


@app.post("/api/agents/<agent_id>/task")
def queue_task(agent_id: str):
    data = request.get_json(silent=True) or {}
    cmd = str(data.get("cmd", "")).strip()
    args = str(data.get("args", ""))
    if not cmd:
        return jsonify({"error": "missing cmd"}), 400
    task = Task(task_id=uuid.uuid4().hex[:12], cmd=cmd, args=args, created_at=now())
    with lock:
        if agent_id not in agents:
            return jsonify({"error": "unknown agent"}), 404
        get_queue(agent_id).append(task)
    return jsonify({"ok": True, "task_id": task.task_id})


@app.get("/api/agents/<agent_id>/results")
def list_results(agent_id: str):
    with lock:
        if agent_id not in agents:
            return jsonify({"error": "unknown agent"}), 404
        items = [
            {
                "task_id": r.task_id,
                "cmd": r.cmd,
                "ok": r.ok,
                "output": r.output,
                "finished_at": r.finished_at,
            }
            for r in get_results(agent_id)
        ]
    return jsonify({"results": items[-100:]})


if __name__ == "__main__":
    port = int(os.environ.get("PORT", "5000"))
    app.run(host="0.0.0.0", port=port, debug=False)
