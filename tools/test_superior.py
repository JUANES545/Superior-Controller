import base64
import json
import subprocess
import sys
import unittest
from unittest.mock import patch

import superior


class ContractTest(unittest.TestCase):
    @patch("superior.subprocess.run")
    def test_release_catalog_defaults_to_standard_authority(self, run):
        tool = {"name": "status", "description": "Read state", "inputSchema": {"type": "object"}}
        reply = {"version": 1, "result": {"version": 1, "tools": [tool]}}
        token = base64.urlsafe_b64encode(json.dumps(reply).encode()).decode().rstrip("=")
        run.return_value = subprocess.CompletedProcess([], 0, f"Result: Bundle[{{reply={token}}}]\n", "")
        self.assertEqual(superior.tools(), [tool])
        self.assertIn("content://io.github.juanes545.superiorcontroller.control", run.call_args.args[0])

    @patch("superior.target", "debug")
    @patch("superior.subprocess.run")
    def test_debug_keeps_its_own_provider(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, "", "missing")
        with self.assertRaises(superior.ControlError):
            superior.invoke("status", {})
        run.assert_called_once()
        self.assertIn("content://com.example.superiorcontroller.control", run.call_args.args[0])

    @patch("superior.invoke")
    def test_invalid_catalog_is_not_advertised(self, invoke):
        tool = {"name": "status", "description": "Read state", "inputSchema": {"type": "object"}}
        for catalog in ([], [tool, tool], [dict(tool, inputSchema={"type": "array"})]):
            invoke.return_value = {"version": 1, "tools": catalog}
            response = superior.rpc({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
            self.assertIn("error", response)

    def test_stdio_negotiation_and_notifications_without_a_phone(self):
        requests = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "ping"},
        ]
        result = subprocess.run([sys.executable, "-I", superior.__file__, "--stdio"],
                                input="".join(json.dumps(item) + "\n" for item in requests),
                                capture_output=True, text=True, check=True, timeout=5)
        init, pong = map(json.loads, result.stdout.splitlines())
        self.assertEqual(init["result"]["protocolVersion"], "2025-06-18")
        self.assertEqual(pong, {"jsonrpc": "2.0", "id": 2, "result": {}})

    @patch("superior.target", "parallel")
    @patch("superior.subprocess.run")
    def test_parallel_does_not_fall_back_to_standard(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, "", "missing")
        with self.assertRaises(superior.ControlError):
            superior.tools()
        run.assert_called_once()
        self.assertIn("content://com.example.superiorcontroller.parallel.control", run.call_args.args[0])

    @patch("superior.subprocess.run")
    def test_usb_transport_keeps_user_text_out_of_shell(self, run):
        token = base64.urlsafe_b64encode(b'{"version":1,"result":{"requested":true}}').decode().rstrip("=")
        run.return_value = subprocess.CompletedProcess([], 0, f"Result: Bundle[{{reply={token}}}]\n", "")
        args = {"name": "A & B; 'ñ' $()", "id": "abc"}
        self.assertTrue(superior.invoke("rename_recording", args)["requested"])
        cmd = run.call_args.args[0]
        self.assertEqual(cmd[:5], ["adb", "-d", "shell", "content", "call"])
        self.assertFalse(run.call_args.kwargs["shell"])
        self.assertRegex(cmd[-1], "^[A-Za-z0-9_-]+$")
        self.assertEqual(json.loads(base64.urlsafe_b64decode(cmd[-1] + "==="))["arguments"], args)

    @patch("superior.invoke")
    def test_mcp_discovers_new_tools_and_forwards_arguments(self, invoke):
        tool = {"name": "future_button", "description": "Button", "inputSchema": {"type": "object"}}
        invoke.return_value = {"version": 1, "tools": [tool]}
        request = {"jsonrpc": "2.0", "id": 42, "method": "tools/list"}
        self.assertEqual(superior.rpc(request)["result"]["tools"], [tool])
        request.update(method="tools/call", params={"name": tool["name"], "arguments": {"v": 1}})
        invoke.side_effect = superior.ControlError("control_disabled")
        self.assertTrue(superior.rpc(request)["result"]["isError"])
        invoke.assert_called_with("future_button", {"v": 1})
        del request["id"]
        self.assertIsNone(superior.rpc(request))
        self.assertEqual(invoke.call_count, 2)

    @patch("superior.subprocess.run")
    def test_empty_usb_reply_identifies_variant_without_retry(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, "", "")
        with self.assertRaisesRegex(superior.ControlError, "standard APK.*Empty USB reply"):
            superior.invoke("status", {})
        run.assert_called_once()

    @patch("superior.subprocess.run")
    def test_missing_reply_is_not_retried(self, run):
        run.return_value = subprocess.CompletedProcess([], 0, "", "offline")
        with self.assertRaisesRegex(superior.ControlError, "offline"):
            superior.invoke("press", {"button": "A", "ms": 100})
        run.assert_called_once()
