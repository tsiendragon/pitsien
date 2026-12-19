package com.sam.pidash.data.remote

import com.sam.pidash.domain.model.*
import kotlinx.serialization.json.*
import java.time.Instant

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
private fun omitted(entry: JsonObject, message: JsonObject?, key: String): Boolean =
    entry.obj("piOmitted")?.bool(key) == true || message?.obj("piOmitted")?.bool(key) == true
private fun eventIdentity(event: JsonObject): String? {
    val data = event.obj("data") ?: return null
    val message = data.obj("message")
    return data.str("messageId") ?: data.str("toolCallId") ?: data.str("id") ?: message?.str("responseId") ?: message?.str("id")
        ?: if (event.str("type").orEmpty().startsWith("message_")) message?.str("role")?.let { "message:$it" }
        else data.str("toolName")?.let { "tool:$it" }
}
private fun messageOf(entry: JsonObject): JsonObject? = when (entry.str("type")) {
    "message" -> entry.obj("message")
    "message_end" -> entry.obj("data")?.obj("message")
    "message_update" -> entry.obj("data")?.let { data -> buildJsonObject {
        put("role", "assistant")
        data["usage"]?.let { put("usage", it) }
        put("content", buildJsonArray {
            (data["blocks"] as? JsonArray).orEmpty().forEach { raw ->
                val block = raw as? JsonObject ?: return@forEach
                val text = block.str("text").orEmpty()
                when (block.str("type")) {
                    "text" -> add(block)
                    "thinking" -> add(buildJsonObject { put("type", "thinking") })
                    "toolcall" -> add(buildJsonObject {
                        put("type", "toolCall"); put("arguments", text)
                        block["toolId"]?.let { put("id", it) }; block["toolName"]?.let { put("name", it) }
                    })
                }
            }
        })
    } }
    else -> null
}
private fun samePersistedMessage(a: JsonObject, b: JsonObject): Boolean {
    val first = messageOf(a) ?: return false
    val second = messageOf(b) ?: return false
    val firstId = if (a.str("type") == "message") a.str("id") else a.obj("data")?.str("entryId")
    val secondId = if (b.str("type") == "message") b.str("id") else b.obj("data")?.str("entryId")
    if (firstId != null && secondId != null && firstId != secondId) return false
    // Text equality alone is NOT identity: consecutive identical user messages are legitimate.
    return first == second && (first["timestamp"] != null || first.str("id") != null)
}

private fun startStream(data: JsonObject): JsonObject? {
    val message = data.obj("message") ?: return null
    if (message.str("role") != "assistant") return null
    val id = data.str("messageId") ?: message.str("responseId") ?: return null
    return buildJsonObject {
        put("messageId", id)
        put("blocks", startBlocks(message))
        message["usage"]?.let { put("usage", it) }
    }
}

private fun startBlocks(message: JsonObject): JsonArray = buildJsonArray {
    when (val content = message["content"]) {
        is JsonPrimitive -> add(buildJsonObject { put("type", "text"); put("text", content) })
        is JsonArray -> content.forEach { raw ->
            val part = raw as? JsonObject
            add(when (part?.str("type")) {
                "text" -> buildJsonObject { put("type", "text"); put("text", part.str("text").orEmpty()) }
                "thinking" -> buildJsonObject { put("type", "thinking") }
                "toolCall" -> buildJsonObject {
                    val args = part["arguments"]
                    put("type", "toolcall")
                    // An empty arguments object is a placeholder before the first tool delta.
                    put("text", if (args is JsonObject && args.isEmpty()) "" else argumentText(args).orEmpty())
                    part["id"]?.let { put("toolId", it) }; part["name"]?.let { put("toolName", it) }
                }
                else -> JsonNull
            })
        }
        else -> Unit
    }
}

private fun accumulate(previous: JsonObject?, data: JsonObject): JsonObject? {
    // A projected timeline replays already-reduced entries as well as raw snapshot events.
    if (data["blocks"] is JsonArray) return data
    val id = data.str("messageId") ?: return null
    val index = (data["blockIndex"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: return null
    val type = data.str("blockType")?.takeIf { it in setOf("text", "thinking", "toolcall") } ?: return null
    val delta = data.str("delta") ?: return null
    val blocks = (previous?.get("blocks") as? JsonArray).orEmpty().toMutableList()
    val block = blocks.getOrNull(index) as? JsonObject
    val info = data.obj("blockInfo")
    while (blocks.size <= index) blocks.add(JsonNull)
    blocks[index] = buildJsonObject {
        block?.forEach { (key, value) -> put(key, value) }
        put("type", type)
        if (type != "thinking") put("text", block?.str("text").orEmpty() + delta)
        info?.get("id")?.let { put("toolId", it) }; info?.get("name")?.let { put("toolName", it) }
    }
    return buildJsonObject {
        put("messageId", id); put("blocks", JsonArray(blocks))
        (data["usage"] ?: previous?.get("usage"))?.let { put("usage", it) }
    }
}

private fun append(entries: MutableList<JsonElement>, event: JsonObject) {
    val type = event.str("type") ?: return
    if (type in setOf("summary_update", "extension_ui", "extension_ui_closed", "extension_ui_notify")) return
    if (type == "message_entry") {
        val entryId = event.obj("data")?.str("entryId") ?: return
        val index = entries.indexOfLast { (it as? JsonObject)?.str("type") == "message_end" }
        if (index >= 0) {
            val carrier = entries[index] as JsonObject
            entries[index] = JsonObject(carrier + ("data" to JsonObject(carrier.obj("data").orEmpty() + ("entryId" to JsonPrimitive(entryId)))))
        }
        return
    }
    val identity = eventIdentity(event)
    fun matches(candidate: JsonElement, expected: String): Boolean {
        val obj = candidate as? JsonObject ?: return false
        return obj.str("type") == expected && (identity == null || eventIdentity(obj) == identity)
    }
    when (type) {
        "message_start", "message_update" -> {
            val data = event.obj("data") ?: return
            val index = entries.indexOfLast { matches(it, "message_update") || matches(it, "message_start") }
            val stream = if (type == "message_start") {
                startStream(data) ?: return
            } else {
                // A snapshot may contain a wire start/update instead of a reduced entry.
                val prior = entries.getOrNull(index) as? JsonObject
                val baseline = prior?.obj("data")?.let {
                    if (prior.str("type") == "message_start") startStream(it) else accumulate(null, it)
                }
                accumulate(baseline, data) ?: return
            }
            val row = JsonObject(event + mapOf("type" to JsonPrimitive("message_update"), "data" to stream))
            if (index >= 0) entries[index] = row else entries.add(row)
        }
        "tool_execution_update" -> {
            val index = entries.indexOfLast { matches(it, type) }
            if (index >= 0) entries[index] = event else entries.add(event)
        }
        "message_end" -> {
            entries.removeAll { matches(it, "message_update") || matches(it, "message_start") }
            if (entries.takeLast(3).none { it is JsonObject && samePersistedMessage(it, event) }) entries.add(event)
        }
        "tool_execution_end" -> {
            entries.removeAll { matches(it, "tool_execution_start") || matches(it, "tool_execution_update") }
            entries.add(event)
        }
        "tool_execution_start" -> entries.add(event)
        "live_feature_snapshot" -> {
            val feature = event.obj("data")?.str("feature")
            val index = entries.indexOfLast { it is JsonObject && it.str("type") == type && it.obj("data")?.str("feature") == feature }
            if (index >= 0) entries[index] = event else entries.add(event)
        }
        else -> entries.add(event)
    }
    if (entries.size > 1000) entries.subList(0, entries.size - 1000).clear()
}

/** null requests an authoritative snapshot after a sequence gap. No optimistic transcript. */
fun reduceLiveEvent(detail: LiveDetail, message: JsonObject): LiveDetail? {
    if (message.str("processInstanceId") != detail.summary.processInstanceId || message.str("type") != "event") return detail
    val sequence = (message["sequence"] as? JsonPrimitive)?.longOrNull ?: return detail
    if (sequence <= detail.summary.eventSequence) return detail
    if (sequence != detail.summary.eventSequence + 1) return null
    val event = message.obj("event") ?: return detail
    val type = event.str("type") ?: return detail
    val data = event.obj("data") ?: buildJsonObject {}
    var summary = detail.summary.copy(eventSequence = sequence)
    when (type) {
        "agent_start" -> summary = summary.copy(status = "running")
        "agent_settled" -> summary = summary.copy(status = "idle")
        "session_info_changed" -> if ("name" in data) summary = summary.copy(sessionName = data.str("name"))
        "model_select" -> runCatching { pidashJson.decodeFromJsonElement<LiveModel>(data.getValue("model")) }.getOrNull()?.let { summary = summary.copy(model = it) }
        "thinking_level_select" -> data.str("level")?.let { summary = summary.copy(thinkingLevel = it) }
        "summary_update" -> {
            data.str("status")?.takeIf { it in setOf("idle", "running", "reconnecting") }?.let { summary = summary.copy(status = it) }
            if ("contextUsage" in data) {
                val usage = runCatching { pidashJson.decodeFromJsonElement<LiveContextUsage?>(data.getValue("contextUsage")) }.getOrNull()
                summary = summary.copy(contextUsage = usage)
            }
        }
    }
    var pending = detail.pendingUi
    if (type == "extension_ui") {
        val request = runCatching { pidashJson.decodeFromJsonElement<LiveUiRequest>(data) }.getOrNull()
        if (request != null && request.method in setOf("confirm", "select", "input", "editor", "sudo")) pending = pending.filterNot { it.id == request.id } + request
    }
    if (type == "extension_ui_closed") pending = pending.filterNot { it.id == data.str("id") }
    val entries = detail.entries.toMutableList()
    append(entries, JsonObject(event + ("sequence" to JsonPrimitive(sequence))))
    return detail.copy(summary = summary, entries = entries, pendingUi = pending)
}

private fun timestamp(value: JsonElement?): Long {
    val primitive = value as? JsonPrimitive ?: return 0
    return primitive.longOrNull ?: runCatching { Instant.parse(primitive.content).toEpochMilli() }.getOrDefault(0)
}
private fun textParts(content: JsonElement?): String = when (content) {
    is JsonPrimitive -> content.contentOrNull.orEmpty()
    is JsonArray -> content.mapNotNull { part ->
        val obj = part as? JsonObject ?: return@mapNotNull null
        when (obj.str("type")) {
            "text" -> obj.str("text")
            "image" -> null
            else -> null
        }
    }.joinToString("\n")
    else -> ""
}

/** Real image parts of one message; never synthesised. */
private fun imageParts(content: JsonElement?): List<LiveImage> = (content as? JsonArray).orEmpty().mapNotNull { part ->
    val obj = part as? JsonObject ?: return@mapNotNull null
    if (obj.str("type") != "image") return@mapNotNull null
    val mime = obj.str("mimeType")?.takeIf { it.startsWith("image/") } ?: return@mapNotNull null
    if (obj.bool("piImageOmitted")) return@mapNotNull LiveImage(mime, "")
    val data = obj.str("data")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    LiveImage(mime, data)
}

private fun preview(value: String): String = if (value.length > 65_536)
    value.take(65_536) + "\n（长内容已截断；完整内容请使用 WebUI）" else value

/** Snapshot rows and streaming rows use the same projection; no event id is a fork entry id. */
fun projectLiveTimeline(detail: LiveDetail): List<LiveTimelineItem> {
    val entries = mutableListOf<JsonElement>()
    detail.entries.forEach { raw ->
        val obj = raw as? JsonObject ?: return@forEach
        if (obj.str("type") == "message") entries.add(obj) else append(entries, obj)
    }
    // A tool start plus its latest partial are one visible card with a stable key.
    val visible = mutableListOf<JsonElement>()
    val toolPositions = mutableMapOf<String, Int>()
    entries.takeLast(1000).forEach { raw ->
        val obj = raw as? JsonObject
        val id = obj?.obj("data")?.str("toolCallId")?.takeIf { obj.str("type").orEmpty().startsWith("tool_execution_") }
        val previousIndex = id?.let { toolPositions[it] }
        if (previousIndex != null) {
            val previous = visible[previousIndex] as JsonObject
            visible[previousIndex] = JsonObject(obj + ("data" to JsonObject(previous.obj("data").orEmpty() + obj.obj("data").orEmpty())))
        } else {
            if (id != null) toolPositions[id] = visible.size
            visible.add(raw)
        }
    }
    val completedTools = visible.mapNotNull { raw ->
        val message = (raw as? JsonObject)?.let(::messageOf)
        message?.takeIf { it.str("role") == "toolResult" }?.str("toolCallId")
    }.toSet()
    // Arguments belong to the call, not to the prose of the message that issued it.
    val callArgs = mutableMapOf<String, String?>()
    visible.forEach { raw ->
        val message = (raw as? JsonObject)?.let(::messageOf) ?: return@forEach
        (message["content"] as? JsonArray)?.forEach { part ->
            val obj = part as? JsonObject ?: return@forEach
            if (obj.str("type") != "toolCall") return@forEach
            val id = obj.str("id") ?: return@forEach
            callArgs[id] = argumentText(obj["arguments"])
        }
    }
    val out = mutableListOf<LiveTimelineItem>()
    // A call, its result and its execution events are one line, so later rows replace
    // earlier ones instead of stacking duplicates in the transcript.
    fun put(item: LiveTimelineItem) {
        val index = out.indexOfFirst { it.id == item.id }
        if (index < 0) { out += item; return }
        val previous = out[index]
        out[index] = item.copy(
            toolArgs = item.toolArgs ?: previous.toolArgs,
            toolName = item.toolName ?: previous.toolName,
            images = if (item.images.isEmpty()) previous.images else item.images,
            forkable = item.forkable || previous.forkable,
            toolArgsOmitted = item.toolArgsOmitted || previous.toolArgsOmitted,
            toolOutputOmitted = item.toolOutputOmitted || previous.toolOutputOmitted,
            imagesOmitted = item.imagesOmitted || previous.imagesOmitted,
        )
    }
    visible.forEachIndexed { index, raw ->
        val entry = raw as? JsonObject ?: return@forEachIndexed
        val type = entry.str("type") ?: return@forEachIndexed
        if (entry.bool("pinned") == true) return@forEachIndexed
        val data = entry.obj("data") ?: buildJsonObject {}
        val message = messageOf(entry)
        if (type == "custom_message" ||
            (type == "message_end" && message?.str("role") == "custom")) {
            val completion = workCompletion(message ?: entry) ?: return@forEachIndexed
            put(
                LiveTimelineItem(
                    id = "completion-${completion.workId}-${entry.str("sequence") ?: "entry-$index"}",
                    role = "completion",
                    text = preview(completion.output.orEmpty()),
                    timestamp = timestamp(
                        entry["timestamp"] ?: data["timestamp"] ?: data.obj("message")?.get("timestamp"),
                    ),
                    status = "done",
                    isError = false,
                    completion = completion,
                )
            )
            return@forEachIndexed
        }
        if (message != null) {
            val role = message.str("role") ?: return@forEachIndexed
            val content = message["content"]
            val text = textParts(content)
            // Every reduced stream contains the complete current blocks. Recount that
            // array instead of adding deltas, which would count a growing block twice.
            val contentCount = (content as? JsonArray)?.count { part ->
                (part as? JsonObject)?.str("type") == "thinking"
            } ?: 0
            val thinkingCount = contentCount.takeIf { it > 0 }
                ?: (message["piThinkingCount"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0
            val errorMessage = message.str("errorMessage")?.takeIf { it.isNotBlank() }
                ?: if (message.str("stopReason") == "error") "模型请求失败，服务端未提供详细原因。" else null
            val toolFailed = (message["isError"] as? JsonPrimitive)?.booleanOrNull == true
            val argsOmitted = omitted(entry, message, "args")
            val outputOmitted = omitted(entry, message, "output")
            val imagesOmitted = omitted(entry, message, "images")
            val entryId = (if (type == "message") entry.str("id") else data.str("entryId"))?.takeIf { it.isNotBlank() }
            val images = imageParts(content)
            val channel = data.str("channel") ?: message.str("channel") ?: entry.str("channel")
            val at = timestamp(message["timestamp"] ?: entry["timestamp"])
            val body = listOfNotNull(text.takeIf { it.isNotBlank() }, errorMessage).joinToString("\n")
                .ifBlank { if (toolFailed) "工具执行失败，未提供详细输出。" else "" }
            val toolCallId = message.str("toolCallId")
            if (role == "toolResult" && toolCallId != null) {
                // The result completes the call line; it never becomes a second card.
                put(
                    LiveTimelineItem(
                        id = "tool-call-$toolCallId",
                        role = "tool",
                        text = preview(body),
                        timestamp = at,
                        toolName = message.str("toolName"),
                        isError = toolFailed || errorMessage != null,
                        channel = channel,
                        status = if (toolFailed || errorMessage != null) "error" else "done",
                        toolCallId = toolCallId,
                        toolArgs = callArgs[toolCallId],
                        images = images,
                        toolArgsOmitted = argsOmitted,
                        toolOutputOmitted = outputOmitted,
                        imagesOmitted = imagesOmitted,
                    )
                )
                return@forEachIndexed
            }
            val contentParts = content as? JsonArray
            // A message that also carries thinking can still be the final answer (models
            // return [thinking, text] constantly). Only a toolCall makes it an interim step;
            // text-less thinking stays folded too.
            val hasToolCallPart = contentParts?.any { (it as? JsonObject)?.str("type") == "toolCall" } == true
            if (body.isNotBlank() || thinkingCount > 0 || images.isNotEmpty()) {
                put(
                    LiveTimelineItem(
                        id = entryId ?: "message-${data.str("messageId") ?: entry.str("sequence") ?: index}-$role",
                        role = role,
                        text = preview(body),
                        timestamp = at,
                        thinkingCount = thinkingCount,
                        toolName = message.str("toolName"),
                        isError = toolFailed || errorMessage != null,
                        entryId = entryId,
                        forkable = role == "user" && entryId != null,
                        channel = channel,
                        status = if (errorMessage != null || toolFailed) "error" else if (type == "message_update") "running" else "done",
                        intermediate = hasToolCallPart || text.isBlank(),
                        images = images,
                        toolArgsOmitted = argsOmitted,
                        toolOutputOmitted = outputOmitted,
                        imagesOmitted = imagesOmitted,
                    )
                )
            }
            // One collapsed line per tool call, in the order the model issued them.
            (content as? JsonArray)?.forEach { part ->
                val obj = part as? JsonObject ?: return@forEach
                if (obj.str("type") != "toolCall") return@forEach
                val id = obj.str("id") ?: return@forEach
                put(
                    LiveTimelineItem(
                        id = "tool-call-$id",
                        role = "tool",
                        text = "",
                        timestamp = at,
                        toolName = obj.str("name") ?: "tool",
                        channel = channel,
                        status = if (id in completedTools) "done" else "running",
                        toolCallId = id,
                        toolArgs = callArgs[id],
                        toolArgsOmitted = argsOmitted,
                    )
                )
            }
            return@forEachIndexed
        }
        if (type.startsWith("tool_execution_")) {
            val toolCallId = data.str("toolCallId")
            if (toolCallId in completedTools) return@forEachIndexed
            val result = data.obj("result") ?: data.obj("partialResult")
            val output = textParts(result?.get("content"))
            val failed = (data["isError"] as? JsonPrimitive)?.booleanOrNull == true
            put(
                LiveTimelineItem(
                    id = "tool-call-${toolCallId ?: entry.str("sequence") ?: index}",
                    role = "tool",
                    text = preview(output.ifBlank { if (type == "tool_execution_end") "已完成" else "执行中…" }),
                    toolName = data.str("toolName") ?: "tool",
                    isError = failed,
                    status = if (failed) "error" else if (type == "tool_execution_end") "done" else "running",
                    toolCallId = toolCallId,
                    toolArgs = data["args"]?.let(::argumentText) ?: toolCallId?.let { callArgs[it] },
                    toolArgsOmitted = omitted(entry, null, "args"),
                    toolOutputOmitted = omitted(entry, null, "output"),
                )
            )
        } else if (type == "error") {
            out += LiveTimelineItem("error-$index", "system", data.str("message") ?: "会话出错", isError = true)
        }
    }
    return out
}

/** Plain text of a tool argument blob; objects keep one line instead of pretty JSON. */
private fun argumentText(value: JsonElement?): String? = when (value) {
    null -> null
    is JsonPrimitive -> value.contentOrNull
    else -> value.toString()
}
