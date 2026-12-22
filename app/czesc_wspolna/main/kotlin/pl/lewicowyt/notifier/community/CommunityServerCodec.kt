package pl.lewicowyt.notifier.community

import org.json.JSONArray
import org.json.JSONObject

/**
 * R-01: (de)serializacja konfiguracji `push` i `primaryFeed` serwera do/z JSON przechowywanego w
 * community_servers. Dzięki temu po zimnym starcie (albo gdy serwer odpowie 304) [CommunityRepository.
 * restoredState] odtwarza manifest Z `push`/`primaryFeed`, więc serwer nie wypada z rejestru push,
 * a jego budziki nadal da się przypisać. Czysta logika — bez bazy i sieci.
 */
object CommunityServerCodec {

    /** push + (1.9.1) blok `delivery` w jednej kolumnie bazy — restoredState musi odtworzyć oba po zimnym starcie / 304. */
    fun pushToJson(push: CommunityPushConfig?, delivery: CommunityDelivery? = null): String? {
        if (push == null && delivery == null) return null
        val o = if (push != null) JSONObject(pushOnlyToJson(push)) else JSONObject()
        delivery?.let { d ->
            o.put(
                "dl",
                JSONObject()
                    .put("on", d.enabled)
                    .put("relays", JSONArray(d.relays))
                    .put("stream", d.streamPath)
                    .put("poll", d.pollPath)
                    .put("keys", JSONObject(d.keys as Map<*, *>))
                    .put("hb", d.heartbeatSec)
                    .put("pi", d.pollIntervalSec),
            )
        }
        return o.toString()
    }

    fun deliveryFromJson(json: String?): CommunityDelivery? = runCatching {
        val d = JSONObject(json ?: return null).optJSONObject("dl") ?: return null
        val relays = d.getJSONArray("relays").let { a -> (0 until a.length()).map { a.getString(it) } }
        val k = d.getJSONObject("keys")
        CommunityDelivery(
            enabled = d.optBoolean("on", true),
            relays = relays,
            streamPath = d.getString("stream"),
            pollPath = d.getString("poll"),
            keys = k.keys().asSequence().associateWith { k.getString(it) },
            heartbeatSec = d.optInt("hb", 210),
            pollIntervalSec = d.optInt("pi", 900),
        )
    }.getOrNull()

    private fun pushOnlyToJson(push: CommunityPushConfig): String = push.let { p ->
        JSONObject().apply {
            put("r", p.registerUrl)
            p.unregisterUrl?.let { put("u", it) }
            if (p.requiresNonPrivateTor) put("nt", true)
            p.relayBase?.let { put("rl", it) }
            if (p.relays.isNotEmpty()) put("rls", JSONArray(p.relays))
            p.fcm?.let {
                put(
                    "fcm",
                    JSONObject()
                        .put("projectId", it.projectId)
                        .put("appId", it.appId)
                        .put("apiKey", it.apiKey)
                        .put("senderId", it.senderId),
                )
            }
        }.toString()
    }

    fun pushFromJson(json: String?): CommunityPushConfig? {
        val o = runCatching { JSONObject(json ?: return null) }.getOrNull() ?: return null
        val register = o.optString("r").ifBlank { null } ?: return null
        val fcm = o.optJSONObject("fcm")?.let {
            val projectId = it.optString("projectId")
            val appId = it.optString("appId")
            val apiKey = it.optString("apiKey")
            val senderId = it.optString("senderId")
            if (projectId.isBlank() || appId.isBlank() || apiKey.isBlank() || senderId.isBlank()) null
            else CommunityFcmConfig(projectId, appId, apiKey, senderId)
        }
        return CommunityPushConfig(
            register,
            o.optString("u").ifBlank { null },
            fcm,
            o.optBoolean("nt", false),
            o.optString("rl").ifBlank { null },
            o.optJSONArray("rls")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList(),
        )
    }

    fun primaryFeedToJson(feed: CommunityPrimaryFeed?): String? = feed?.let { f ->
        JSONObject().apply {
            put("creators", JSONArray(f.creators))
            put(
                "videos",
                JSONArray().apply {
                    f.videos.forEach { v ->
                        put(
                            JSONObject()
                                .put("channelId", v.channelId)
                                .put("videoId", v.videoId)
                                .apply { v.publishedAtMillis?.let { put("publishedAtMillis", it) } },
                        )
                    }
                },
            )
        }.toString()
    }

    fun primaryFeedFromJson(json: String?): CommunityPrimaryFeed? {
        val o = runCatching { JSONObject(json ?: return null) }.getOrNull() ?: return null
        val creators = o.optJSONArray("creators")?.let { a ->
            buildList { for (i in 0 until a.length()) a.optString(i).ifBlank { null }?.let { add(it) } }
        }.orEmpty()
        val videos = o.optJSONArray("videos")?.let { a ->
            buildList {
                for (i in 0 until a.length()) {
                    val v = a.optJSONObject(i) ?: continue
                    val ch = v.optString("channelId").ifBlank { null } ?: continue
                    val vid = v.optString("videoId").ifBlank { null } ?: continue
                    add(CommunityPrimaryVideo(ch, vid, if (v.has("publishedAtMillis")) v.optLong("publishedAtMillis") else null))
                }
            }
        }.orEmpty()
        if (creators.isEmpty() && videos.isEmpty()) return null
        return CommunityPrimaryFeed(creators, videos)
    }
}
