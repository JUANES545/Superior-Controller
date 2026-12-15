"""USB-only Superior Controller client and newline-delimited MCP server (Python 3.10+)."""

import argparse
import base64
import json
import os
import re
import subprocess
import sys

VERSION = 1
URIS = {"standard": "content://io.github.juanes545.superiorcontroller.control",
        "debug": "content://com.example.superiorcontroller.control",
        "parallel": "content://com.example.superiorcontroller.parallel.control"}
target = "standard"
PROTOCOLS = ("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")


class ControlError(Exception):
    pass


def invoke(name, arguments):
    if not isinstance(name, str) or not re.fullmatch(r"[a-z][a-z0-9_]{0,63}", name):
        raise ControlError("Invalid action name")
    if not isinstance(arguments, dict):
        raise ControlError("Arguments must be a JSON object")
    payload = json.dumps({"version": VERSION, "name": name, "arguments": arguments},
                         separators=(",", ":"), allow_nan=False, ensure_ascii=False).encode()
    token = base64.urlsafe_b64encode(payload).rstrip(b"=").decode("ascii")
    if len(token) > 16000:
        raise ControlError("Request too large (12000 UTF-8 bytes maximum)")
    # The only variable remote-shell argument is base64url, never user-supplied syntax.
    cmd = ["adb", "-d", "shell", "content", "call", "--uri", URIS[target],
           "--method", "invoke", "--arg", token]
    env = os.environ.copy()
    for key in ("ANDROID_SERIAL", "ADB_SERVER_SOCKET", "ANDROID_ADB_SERVER_ADDRESS",
                "ANDROID_ADB_SERVER_PORT", "ADB_SERVER_PORT"):
        env.pop(key, None)
    try:
        proc = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL, timeout=8,
                              env=env, encoding="utf-8", errors="replace", shell=False)
    except subprocess.TimeoutExpired as exc:
        raise ControlError("ADB timed out; check status before retrying") from exc
    except OSError as exc:
        raise ControlError(f"Cannot launch adb: {exc}") from exc
    match = re.fullmatch(r"Result: Bundle\[\{reply=([A-Za-z0-9_-]+)\}\]", proc.stdout.strip())
    if proc.returncode or not match:
        reason = (proc.stderr.strip() or proc.stdout.strip())[:300]
        if not reason:
            reason = f"Empty USB reply (adb exit {proc.returncode}); check the cable and status before retrying"
        raise ControlError(f"Expected one authorized USB device and the {target} APK. {reason}")
    try:
        reply = json.loads(base64.urlsafe_b64decode(match[1] + "==="))
    except ValueError as exc:
        raise ControlError("Malformed Android reply") from exc
    if not isinstance(reply, dict) or reply.get("version") != VERSION:
        raise ControlError("Incompatible Android protocol")
    if "error" in reply:
        raise ControlError(str(reply["error"]))
    if not isinstance(reply.get("result"), dict):
        raise ControlError("Missing Android result")
    return reply["result"]


def tools():
    result = invoke("capabilities", {})
    catalog = result.get("tools")
    if result.get("version") != VERSION or not isinstance(catalog, list) or not catalog:
        raise ControlError("Incompatible capabilities")
    names = set()
    for tool in catalog:
        if not isinstance(tool, dict):
            raise ControlError("Invalid Android tool")
        name = tool.get("name")
        schema = tool.get("inputSchema")
        if (not isinstance(name, str) or not re.fullmatch(r"[a-z][a-z0-9_]{0,63}", name)
                or name in names or not isinstance(tool.get("description"), str)
                or not isinstance(schema, dict) or schema.get("type") != "object"):
            raise ControlError("Invalid or duplicate Android tool")
        names.add(name)
    return catalog


def rpc(request):
    def error(code, message):
        return {"jsonrpc": "2.0", "id": rid, "error": {"code": code, "message": message}}

    rid = request.get("id") if isinstance(request, dict) else None
    if not isinstance(request, dict) or request.get("jsonrpc") != "2.0" or not isinstance(request.get("method"), str):
        return error(-32600, "Invalid request")
    if "id" not in request:
        return None  # Notifications never dispatch controller actions.
    if type(rid) not in (int, str):
        return error(-32600, "Invalid request id")
    method = request["method"]
    params = request.get("params", {})
    if not isinstance(params, dict):
        return error(-32602, "Expected object params")
    try:
        if method == "initialize":
            version = params.get("protocolVersion")
            result = {"protocolVersion": version if version in PROTOCOLS else PROTOCOLS[0],
                      "capabilities": {"tools": {"listChanged": False}},
                      "serverInfo": {"name": "superior-controller-mcp", "version": "1.0.0"}}
        elif method == "ping":
            result = {}
        elif method == "tools/list":
            result = {"tools": tools()}
        elif method == "tools/call":
            if not isinstance(params.get("name"), str) or not isinstance(params.get("arguments", {}), dict):
                return error(-32602, "Expected name and object arguments")
            data = invoke(params["name"], params.get("arguments", {}))
            result = {"content": [{"type": "text", "text": json.dumps(data)}], "isError": False}
        else:
            return error(-32601, "Method not found")
    except (ControlError, ValueError) as exc:
        if method != "tools/call":
            return error(-32000, str(exc))
        result = {"content": [{"type": "text", "text": str(exc)}], "isError": True}
    return {"jsonrpc": "2.0", "id": rid, "result": result}


def serve():
    for line in sys.stdin.buffer:
        try:
            response = rpc(json.loads(line))
        except (ValueError, RecursionError):
            response = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}}
        if response is not None:
            print(json.dumps(response, allow_nan=False), flush=True)


def arguments(parts):
    if parts == ["-"]:
        return json.load(sys.stdin)
    if len(parts) == 1 and parts[0].startswith("{"):
        return json.loads(parts[0])
    result = {}
    for part in parts:
        key, sep, raw = part.partition("=")
        if not sep or not key or key in result:
            raise ControlError("Use unique key=value arguments or a JSON object")
        try:
            result[key] = json.loads(raw)
        except json.JSONDecodeError:
            result[key] = raw
    return result


def main():
    global target
    parser = argparse.ArgumentParser(prog="superior", description=__doc__)
    parser.add_argument("--variant", choices=URIS, default="standard", help="Select the installed Android package")
    parser.add_argument("--stdio", action="store_true", help="Run superior-controller-mcp")
    parser.add_argument("action", nargs="?", default="list", help="list, describe NAME, or an Android action")
    parser.add_argument("args", nargs="*", help="key=value pairs, JSON object, or - for JSON stdin")
    args = parser.parse_args()
    target = args.variant
    if args.stdio:
        serve()
        return
    try:
        if args.action == "list":
            if args.args:
                raise ControlError("list takes no arguments; use describe NAME")
            for tool in tools():
                print(f"{tool['name']:22} {tool['description']}")
            return
        if args.action == "describe":
            data = next((tool for tool in tools() if [tool["name"]] == args.args), None)
            if data is None:
                raise ControlError("Use describe NAME with an action from list")
        else:
            data = invoke(args.action, arguments(args.args))
        print(json.dumps(data, indent=2))
    except (ControlError, ValueError, RecursionError) as exc:
        if str(exc) == "control_disabled":
            parser.exit(1, f"superior: control_disabled ({target}). Approve ADB control on the phone "
                           "under Settings > Developer options.\n")
        parser.exit(1, f"superior: {exc}\n")


if __name__ == "__main__":
    main()
