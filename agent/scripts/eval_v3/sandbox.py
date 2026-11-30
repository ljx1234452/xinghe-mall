"""Start and remove a Compose project dedicated to synthetic mall evaluation data."""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
from dataclasses import dataclass
from pathlib import Path
from secrets import token_hex

from dotenv import dotenv_values

from scripts.eval_v3.common import ROOT, load_json, save_json

PROJECT = re.compile(r"^xinghe-v3-[0-9a-f]{6,12}$")
SERVICES = ("mall_app", "agent_service", "mall_mcp", "mysql", "redis")
EVAL_SETTINGS = {
    "DASHSCOPE_API_KEY",
    "DASHSCOPE_BASE_URL",
    "DASHSCOPE_MODEL",
    "LANGSMITH_TRACING",
    "LANGSMITH_API_KEY",
    "LANGSMITH_PROJECT",
    "LANGSMITH_ENDPOINT",
    "HF_ENDPOINT",
}
SANDBOX_SECRETS = (
    "MYSQL_ROOT_PASSWORD",
    "XINGHE_DB_PASSWORD",
    "XINGHE_ASSISTANT_AUTH_SECRET",
    "MALL_TOOLS_SECRET",
    "XINGHE_PLATFORM_ADMIN_PASSWORD",
)


@dataclass(frozen=True)
class Sandbox:
    project: str
    base_url: str
    release: Path
    env_file: Path
    override: Path | None = None

    @classmethod
    def read(cls, path: Path) -> Sandbox:
        values = load_json(path)
        project = values["project"]
        url = values["base_url"]
        if not PROJECT.fullmatch(project) or not re.fullmatch(r"http://127\.0\.0\.1:[0-9]+", url):
            raise ValueError("Expected a local xinghe-v3 evaluation sandbox.")
        env_file = Path(values["env_file"]).resolve()
        override = Path(values["override"]).resolve() if values.get("override") else None
        if any(item.parent != path.resolve().parent for item in (env_file, override) if item):
            raise ValueError("Sandbox settings must be stored next to the sandbox state file.")
        return cls(project, url, Path(values["release"]).resolve(), env_file, override)

    def compose(self, *args: str, capture: bool = True, input_text: str | None = None) -> str:
        command = [
            "docker",
            "compose",
            "--project-name",
            self.project,
            "--env-file",
            str(self.env_file),
            "-f",
            str(self.release / "compose.yaml"),
        ]
        if self.override:
            command.extend(["-f", str(self.override)])
        clean_env = {
            name: value
            for name, value in os.environ.items()
            if name not in EVAL_SETTINGS
            and name not in SANDBOX_SECRETS
            and not name.startswith(
                ("COMPOSE_", "MALL_", "AGENT_", "XINGHE_", "LANGCHAIN_", "SPRING_")
            )
        }
        result = subprocess.run(
            [*command, *args],
            cwd=self.release,
            env=clean_env,
            check=True,
            text=True,
            capture_output=capture,
            input=input_text,
        )
        return result.stdout or ""

    def container(self, service: str) -> str:
        result = self.compose("ps", "--quiet", service).strip()
        if not re.fullmatch(r"[0-9a-f]{12,64}", result):
            raise RuntimeError(f"Missing single running sandbox container for {service}.")
        return result

    def verify(self) -> dict:
        containers = [self.container(service) for service in SERVICES]
        found = json.loads(subprocess.check_output(["docker", "inspect", *containers], text=True))
        for row, service in zip(found, SERVICES, strict=True):
            labels = row["Config"]["Labels"]
            if (
                labels.get("com.docker.compose.project") != self.project
                or labels.get("com.docker.compose.service") != service
                or row["State"]["Health"]["Status"] != "healthy"
            ):
                raise RuntimeError(f"Unhealthy or mismatched sandbox service {service}.")
        port = self.compose("port", "mall_app", "8818").strip()
        if self.base_url != "http://" + port:
            raise RuntimeError("Compose storefront port differs from the evaluation target.")
        mysql_mount = next(
            part
            for part in found[SERVICES.index("mysql")]["Mounts"]
            if part["Destination"] == "/var/lib/mysql"
        )
        if mysql_mount.get("Name") != f"{self.project}_mysql_data":
            raise RuntimeError("The sandbox MySQL volume is not isolated.")
        return {service: row["Image"] for row, service in zip(found, SERVICES, strict=True)}

    def query(self, sql: str) -> list[list[str]]:
        if not sql.lstrip().upper().startswith("SELECT ") or ";" in sql:
            raise ValueError("Only a single SELECT is used for evaluation evidence.")
        output = self.compose(
            "exec",
            "-T",
            "mysql",
            "sh",
            "-ec",
            'MYSQL_PWD="$XINGHE_DB_PASSWORD" mysql --batch --skip-column-names -u xinghe_app xinghe_mall',
            input_text=sql + ";\n",
        )
        return [line.split("\t") for line in output.splitlines()]


def start(args) -> None:
    state = args.state.resolve()
    release = args.release.resolve()
    if not (release / "compose.yaml").exists() or not (release / "agent").is_dir():
        raise SystemExit("Pass the xinghe-mall-release directory via --release.")
    if state.exists():
        raise SystemExit(f"Choose a new state file or remove its old sandbox first: {state}")
    state.parent.mkdir(parents=True, exist_ok=True)
    project = f"xinghe-v3-{token_hex(4)}"
    env_file = state.with_name(project + ".env")
    upstream = dotenv_values(release / ".env")
    values = {name: upstream[name] for name in EVAL_SETTINGS if upstream.get(name)}
    if not values.get("DASHSCOPE_API_KEY"):
        raise SystemExit("Set DASHSCOPE_API_KEY in the release .env first.")
    values.update({name: token_hex(24) for name in SANDBOX_SECRETS})
    values.update(
        {
            "SPRING_PROFILES_ACTIVE": "redis-session,demo",
            "MALL_SUPPORT_MODE": "qwen",
            "MALL_HOST_PORT": str(args.mall_port),
            "AGENT_HOST_PORT": str(args.agent_port),
            "XINGHE_AGENT_IMAGE_TAG": project,
        }
    )
    with os.fdopen(os.open(env_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as output:
        for name, value in sorted(values.items()):
            if any(char in value for char in ("\n", "\r", "'")):
                raise ValueError(f"Unexpected character in {name}.")
            output.write(f"{name}='{value}'\n")
    base_url = f"http://127.0.0.1:{args.mall_port}"
    save_json(
        state,
        {
            "project": project,
            "base_url": base_url,
            "release": str(release),
            "env_file": str(env_file),
        },
    )
    sandbox = Sandbox.read(state)
    print(f"Isolated Compose project {project} at {base_url}", flush=True)
    sandbox.compose("up", "-d", "--build", "--wait", "--wait-timeout", "240", capture=False)
    sandbox.verify()
    if (ROOT / "data/models").exists():
        subprocess.run(
            [
                "docker",
                "cp",
                str(ROOT / "data/models") + "/.",
                sandbox.container("agent_service") + ":/app/data/models/",
            ],
            check=True,
        )


def stop(state: Path) -> None:
    sandbox = Sandbox.read(state)
    sandbox.compose("down", "--volumes", "--remove-orphans", capture=False)
    sandbox.env_file.unlink(missing_ok=True)
    if sandbox.override and sandbox.override.parent == state.resolve().parent:
        sandbox.override.unlink(missing_ok=True)
    state.unlink()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    cmds = parser.add_subparsers(dest="command", required=True)
    up = cmds.add_parser("up")
    up.add_argument("--release", type=Path, required=True)
    up.add_argument("--state", type=Path, required=True)
    up.add_argument("--mall-port", type=int, default=28818)
    up.add_argument("--agent-port", type=int, default=28090)
    down = cmds.add_parser("down")
    down.add_argument("--state", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "up":
        if not all(1024 <= port <= 65535 for port in (args.mall_port, args.agent_port)):
            parser.error("Sandbox ports must be in 1024–65535.")
        start(args)
    else:
        stop(args.state)


if __name__ == "__main__":
    main()
