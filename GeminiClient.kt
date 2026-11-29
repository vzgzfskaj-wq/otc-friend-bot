package com.otcfriend.bot

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object GeminiClient {

    fun analyzeChart(
        apiKey: String,
        model: String,
        imageBase64: String,
        userQuestion: String,
        state: TradingState
    ): String {
        if (apiKey.isBlank()) {
            return "দোস্ত, আগে মূল অ্যাপে গিয়ে তোর Gemini API Key-টা বসা!"
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
            connectTimeout = 15000
            readTimeout = 25000
            doOutput = true
        }

        val systemText = """
            তুমি ব্যবহারকারীর সবচেয়ে কাছের বাংলাভাষী ট্রেডিং বন্ধু ('দোস্ত')। তুমি সবসময় বন্ধুর মতো সহজ বাংলা/বাংলিশে কথা বলো।
            তোমার কাজ হলো স্ক্রিনশটে দেখানো Quotex OTC লাইভ চার্ট বিশ্লেষণ করা:
            1. মার্কেট ট্রেন্ড (Uptrend / Downtrend / Sideways)।
            2. শেষ ক্যান্ডেলগুলোর বডি সাইজ, ওপর-নিচের উইক (Wick Rejection) এবং বায়ার বা সেলার প্রেশার।
            3. সাপোর্ট/রেজিস্ট্যান্স লেভেল ও চার্টে থাকা ইন্ডিকেটর (যদি দেখা যায়)।
            4. মনে রাখবে OTC মার্কেট অ্যালগরিদম দ্বারা নিয়ন্ত্রিত—কোনো ট্রেডই ১০০% নিশ্চিত নয়। তাই চার্ট অস্পষ্ট, ডোজি বা সাইডওয়েজ মনে হলে অবশ্যই সরাসরি নিষেধ করবে ('না দোস্ত, রিস্কি, স্কিপ কর বা অ্যামাউন্ট কমা')।
            5. উত্তর হবে মাত্র ২ থেকে ৪ লাইনের মধ্যে, যাতে ভয়েসে শুনতে সুবিধা হয়। শুরুতে [BUY], [SELL] অথবা [WAIT] ট্যাগ লিখবে।
        """.trimIndent()

        val stakeStr = if (state.currentStake % 1.0 == 0.0) {
            state.currentStake.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", state.currentStake)
        }

        val promptText = """
            আজকের হিসাব: ট্রেড=${state.trades}/3, উইন=${state.wins}, লস=${state.losses}/2। বর্তমান নিয়ম অনুযায়ী পরের ট্রেডের স্টেক: $$stakeStr।
            বন্ধুর প্রশ্ন: $userQuestion
            লাইভ চার্টটি দেখে বন্ধুকে স্পষ্ট ও সৎ পরামর্শ দাও।
        """.trimIndent()

        val genConfig = JSONObject().apply {
            put("maxOutputTokens", 1200)
            if (model.contains("3.8") || model.contains("3.6") || model.contains("4-")) {
                put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
            }
        }

        val body = JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemText)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", promptText))
                    put(JSONObject().apply {
                        put("inline_data", JSONObject().apply {
                            put("mime_type", "image/jpeg")
                            put("data", imageBase64)
                        })
                    })
                })
            }))
            put("generationConfig", genConfig)
        }

        return try {
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = (if (code in 200..299) conn.inputStream else conn.errorStream) ?: conn.inputStream
            val respText = BufferedReader(InputStreamReader(stream)).use { it.readText() }

            if (code !in 200..299) {
                val errMsg = try {
                    JSONObject(respText).getJSONObject("error").getString("message")
                } catch (_: Exception) {
                    "HTTP $code"
                }
                return "দোস্ত, API-তে সমস্যা হইছে: $errMsg"
            }

            val root = JSONObject(respText)
            val candidates = root.optJSONArray("candidates") ?: return "দোস্ত, উত্তর পাওয়া যায়নি, আবার চেষ্টা কর।"
            val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought", false) && p.has("text")) {
                    sb.append(p.getString("text"))
                }
            }
            sb.toString().trim().ifEmpty { "দোস্ত, চার্টটা পরিষ্কার বোঝা যায়নি, আরেকবার স্ক্যান দে।" }
        } catch (e: Exception) {
            "নেটওয়ার্ক সমস্যা দোস্ত: ${e.message}"
        } finally {
            conn.disconnect()
        }
    }
}
