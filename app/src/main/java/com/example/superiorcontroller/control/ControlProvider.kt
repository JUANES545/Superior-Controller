package com.example.superiorcontroller.control

import android.content.ContentProvider
import android.content.ContentValues
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.StringReader

internal const val VERSION = 1
private const val FLAGS = Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING
private const val SHELL_UID = 2000

internal class CommandError(val code: String) : Exception(code)
internal fun ensure(condition: Boolean, code: String) {
    if (!condition) throw CommandError(code)
}

// ContentProvider.call does not enforce read/write permissions for individual methods.
class ControlProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (Binder.getCallingUid() != SHELL_UID) throw SecurityException("ADB shell only")
        val start = SystemClock.elapsedRealtimeNanos()
        val response = try {
            ensure(method == "invoke" && arg != null && arg.length <= 16000 &&
                arg.matches(Regex("[A-Za-z0-9_-]+")), "invalid_request")
            val request = readRequest(String(Base64.decode(arg, FLAGS), Charsets.UTF_8))
            ensure(request.get("version") is Number && request.getDouble("version") == VERSION.toDouble(),
                "unsupported_version")
            val name = request.get("name") as? String ?: throw CommandError("invalid_request")
            val args = request.getJSONObject("arguments")
            ensure(request.length() == 3, "invalid_request")
            val action = catalog[name] ?: throw CommandError("unknown_action")
            validate(action.schema, args)
            val result = if (name == "capabilities") capabilities() else {
                val session = ControlSession.active ?: throw CommandError("control_disabled")
                // Only the Binder worker waits. Dead requests must not execute later on main.
                runBlocking {
                    withTimeout(2500) {
                        withContext(Dispatchers.Main) { session.invoke(action, args, start) }
                    }
                }
            }
            JSONObject().put("result", result)
        } catch (e: CommandError) {
            JSONObject().put("error", e.code)
        } catch (_: TimeoutCancellationException) {
            JSONObject().put("error", "timeout_check_state")
        } catch (_: SecurityException) {
            JSONObject().put("error", "permission_required")
        } catch (_: ActivityNotFoundException) {
            JSONObject().put("error", "discovery_unavailable")
        } catch (_: IllegalArgumentException) {
            JSONObject().put("error", "invalid_request")
        } catch (_: IOException) {
            JSONObject().put("error", "invalid_json")
        } catch (_: JSONException) {
            JSONObject().put("error", "invalid_json")
        }
        val bytes = response.put("version", VERSION).toString().toByteArray()
        val bounded = if (bytes.size <= 128 * 1024) bytes
            else """{"version":$VERSION,"error":"response_too_large"}""".toByteArray()
        return Bundle().apply { putString("reply", Base64.encodeToString(bounded, FLAGS)) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

internal fun readRequest(text: String): JSONObject = JsonReader(StringReader(text)).use { reader ->
    fun read(depth: Int): Any {
        ensure(depth <= 8, "too_deep")
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    ensure(!has(key), "duplicate_key")
                    put(key, read(depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                while (reader.hasNext()) put(read(depth + 1))
                reader.endArray()
            }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
            else -> throw CommandError("invalid_json")
        }
    }
    val request = read(0) as? JSONObject ?: throw CommandError("invalid_request")
    ensure(reader.peek() == JsonToken.END_DOCUMENT, "trailing_json")
    request
}
