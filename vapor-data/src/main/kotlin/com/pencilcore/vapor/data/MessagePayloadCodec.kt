// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/**
 * `message.payloadJson` 的结构版本与升级入口（对应 [MessageRecord.schemaVersion]）。
 *
 * 约定：
 * - 只允许新增带默认值的字段；改名 / 删字段 / 改类型 / 改语义时必须把 [MessageRecord.CURRENT_SCHEMA_VERSION] +1，
 *   并在 [migrate] 里补上「旧版本 → 新版本」的 JSON 转换；
 * - 没有 `schemaVersion` 字段的旧存档按 v1 处理（引入版本字段前的全部历史数据都是 v1）；
 * - 版本比当前代码更新（用户装回旧版本）的载荷拒绝解码：返回 null，由 VaporStore 把原始行原样保留，不猜测也不删除。
 */
internal object MessagePayloadCodec {
    /** 历史数据没有版本字段，统一按引入版本字段时的 v1 读取。 */
    const val LEGACY_ASSUMED_VERSION = 1

    fun decode(json: Json, raw: String): MessageRecord? = runCatching {
        // 快速路径：当前结构仍是初始版本时直接解码成对象，省掉 parseToJsonElement 的 DOM 中转
        // （冷启动要全量解码所有历史消息，DOM 中转会慢很多）。未来升级 schema 后自动走下面的迁移路径。
        if (MessageRecord.CURRENT_SCHEMA_VERSION == LEGACY_ASSUMED_VERSION) {
            val record = json.decodeFromString(MessageRecord.serializer(), raw)
            return@runCatching if (record.schemaVersion > MessageRecord.CURRENT_SCHEMA_VERSION) null else record
        }
        val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: LEGACY_ASSUMED_VERSION
        if (version > MessageRecord.CURRENT_SCHEMA_VERSION) return@runCatching null
        val upgraded = migrate(obj, version)
        json.decodeFromJsonElement(MessageRecord.serializer(), upgraded)
    }.getOrNull()

    /**
     * 逐级升级载荷 JSON：新增 v2 时在这里写 `if (version < 2) { ... }`，并保持从任意旧版本一路升到当前版本。
     * v1 是初始版本，结构与当前一致，原样返回。
     */
    @Suppress("UNUSED_PARAMETER")
    private fun migrate(source: JsonObject, fromVersion: Int): JsonElement {
        var current: JsonObject = source
        // 例：if (fromVersion < 2) { current = JsonObject(current + ("newField" to JsonPrimitive(...))) }
        return current
    }
}