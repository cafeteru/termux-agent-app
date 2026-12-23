package com.termux.agent.infrastructure.agent

import com.termux.agent.domain.model.ChatMessage

/**
 * Reads Claude Code conversations. The CLI stores one JSONL line per content block, so the
 * remote script joins them into one compact line per message before [parseLine] sees them.
 * It needs `python3` in Termux.
 */
object ClaudeTranscriptParser {

    // No single quotes allowed so wrapping in `sh -c '...'` works across login shells.
    internal const val READ_TRANSCRIPT_BY_ID_COMMAND =
        "sh -c 'IFS= read -r id || exit 0; " +
            "case \"\$id\" in \"\"|*/*|*..*|*\" \"*|*\"*\"*) exit 1 ;; esac; " +
            "command -v python3 >/dev/null 2>&1 || exit 0; " +
            "for f in \"\$HOME\"/.claude/projects/*/\"\$id\".jsonl; do [ -r \"\$f\" ] && break; done; " +
            "[ -r \"\$f\" ] || exit 0; " +
            "python3 - \"\$f\" << \"PYEOF\"\n" +
            "import json, sys\n" +
            "entries, replies = [], {}\n" +
            "with open(sys.argv[1], \"r\", encoding=\"utf-8\", errors=\"replace\") as fh:\n" +
            "    for line in fh:\n" +
            "        try:\n" +
            "            d = json.loads(line)\n" +
            "        except Exception:\n" +
            "            continue\n" +
            "        kind = d.get(\"type\")\n" +
            "        if kind not in (\"user\", \"assistant\"):\n" +
            "            continue\n" +
            "        if d.get(\"isMeta\") or d.get(\"isSidechain\") or d.get(\"isCompactSummary\"):\n" +
            "            continue\n" +
            "        msg = d.get(\"message\") or {}\n" +
            "        blocks = msg.get(\"content\")\n" +
            "        if isinstance(blocks, str):\n" +
            "            blocks = [{\"type\": \"text\", \"text\": blocks}]\n" +
            "        blocks = [b for b in blocks or [] if isinstance(b, dict)]\n" +
            "        texts = [str(b.get(\"text\", \"\")).strip() for b in blocks if b.get(\"type\") == \"text\"]\n" +
            "        stamp = d.get(\"timestamp\", \"\") or \"\"\n" +
            "        if kind == \"user\":\n" +
            "            text = \"\\n\".join(t for t in texts if t and not t.startswith((\"<\", \"[Request interrupted\", \"Caveat:\")))\n" +
            "            if text:\n" +
            "                entries.append({\"type\": kind, \"timestamp\": stamp, \"texts\": [text], \"tools\": [], \"stop\": None})\n" +
            "            continue\n" +
            "        key = msg.get(\"id\") or d.get(\"uuid\")\n" +
            "        entry = replies.get(key)\n" +
            "        if entry is None:\n" +
            "            entry = {\"type\": kind, \"timestamp\": stamp, \"texts\": [], \"tools\": [], \"stop\": None}\n" +
            "            replies[key] = entry\n" +
            "            entries.append(entry)\n" +
            "        entry[\"stop\"] = msg.get(\"stop_reason\") or entry[\"stop\"]\n" +
            "        entry[\"texts\"] += [t for t in texts if t]\n" +
            "        for b in blocks:\n" +
            "            if b.get(\"type\") != \"tool_use\":\n" +
            "                continue\n" +
            "            args = b.get(\"input\") or {}\n" +
            "            detail = args.get(\"command\") or args.get(\"file_path\") or args.get(\"pattern\") or \"\"\n" +
            "            detail = str(detail).strip().replace(\"\\n\", \" \")[:160]\n" +
            "            name = str(b.get(\"name\", \"tool\"))\n" +
            "            entry[\"tools\"].append(name + \": \" + detail if detail else name)\n" +
            "out, size, index = [], 0, 0\n" +
            "for e in entries:\n" +
            "    # Thinking only, or text whose tool call is not written yet: not an answer.\n" +
            "    if not e[\"tools\"] and (not e[\"texts\"] or e[\"stop\"] == \"tool_use\"):\n" +
            "        continue\n" +
            "    item = {\"type\": e[\"type\"], \"step_index\": index, \"timestamp\": e[\"timestamp\"]}\n" +
            "    item[\"content\"] = \"\\n\\n\".join(e[\"texts\"])[:20000]\n" +
            "    item[\"tools\"] = e[\"tools\"]\n" +
            "    out.append(json.dumps(item, ensure_ascii=False))\n" +
            "    index += 1\n" +
            "kept = []\n" +
            "for line in reversed(out[-200:]):\n" +
            "    size += len(line.encode(\"utf-8\", \"replace\")) + 1\n" +
            "    if size > 450000:\n" +
            "        break\n" +
            "    kept.append(line)\n" +
            "sys.stdout.buffer.write(\"\".join(l + \"\\n\" for l in reversed(kept)).encode(\"utf-8\", \"replace\"))\n" +
            "PYEOF\n" +
            "exit 0'"

    // Possessive quantifiers: long replies overflow the stack with a backtracking group.
    private const val STRING = """"((?:[^"\\]++|\\.)*+)""""

    private val TYPE_REGEX = Regex("""^\{\s*"type"\s*:\s*$STRING""")
    private val STEP_INDEX_REGEX = Regex("""[,{]\s*"step_index"\s*:\s*(\d+)""")
    private val TIMESTAMP_REGEX = Regex("""[,{]\s*"timestamp"\s*:\s*$STRING""")
    private val CONTENT_REGEX = Regex("""[,{]\s*"content"\s*:\s*$STRING""")
    private val TOOLS_KEY_REGEX = Regex("""[,{]\s*"tools"\s*:\s*\[""")
    private val STRING_REGEX = Regex(STRING)

    fun parseLine(jsonLine: String): ChatMessage? {
        val line = jsonLine.trim()
        val type = TYPE_REGEX.find(line)?.groupValues?.get(1)
        if (type != "user" && type != "assistant") return null
        // Raw CLI lines carry no step index and are not handled here.
        val stepIndex = STEP_INDEX_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return null

        val content = CONTENT_REGEX.find(line)?.let { unescapeJson(it.groupValues[1]) }.orEmpty()
        val tools = TOOLS_KEY_REGEX.find(line)?.let { match ->
            // "tools" is the last key, so every string after it is one tool.
            STRING_REGEX.findAll(line, match.range.last + 1).map { unescapeJson(it.groupValues[1]) }.toList()
        }.orEmpty()
        if (content.isBlank() && tools.isEmpty()) return null

        return ChatMessage(
            stepIndex = stepIndex,
            sender = if (type == "user") "user" else "agent",
            content = content.ifBlank { "Executing ${tools.joinToString(", ")}" },
            timestamp = TIMESTAMP_REGEX.find(line)?.let { unescapeJson(it.groupValues[1]) }.orEmpty(),
            toolCalls = tools
        )
    }

    private fun unescapeJson(value: String): String =
        ESCAPE_REGEX.replace(value) { match ->
            val escape = match.groupValues[1]
            when (escape[0]) {
                'n' -> "\n"
                'r' -> "\r"
                't' -> "\t"
                'b' -> "\b"
                'f' -> "\u000C"
                'u' -> if (escape.length == 5) escape.drop(1).toInt(16).toChar().toString() else match.value
                else -> escape
            }
        }

    private val ESCAPE_REGEX = Regex("""\\(u[0-9a-fA-F]{4}|.)""")
}
