package com.otcfriend.bot

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TradingState(
    val trades: Int,
    val wins: Int,
    val losses: Int,
    val baseStake: Double,
    val currentStake: Double,
    val isLocked: Boolean,
    val lockReason: String
)

class RuleEngine(context: Context) {
    private val prefs = context.getSharedPreferences("otc_friend_prefs", Context.MODE_PRIVATE)

    companion object {
        const val MAX_TRADES = 3
        const val MAX_LOSSES = 2
    }

    private fun todayString(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    private fun ensureToday() {
        val today = todayString()
        val savedDate = prefs.getString("session_date", "")
        if (savedDate != today) {
            val base = getBaseStake()
            prefs.edit()
                .putString("session_date", today)
                .putInt("trades", 0)
                .putInt("wins", 0)
                .putInt("losses", 0)
                .putFloat("current_stake", base.toFloat())
                .putBoolean("is_locked", false)
                .putString("lock_reason", "")
                .apply()
        }
    }

    fun saveSettings(apiKey: String, model: String, baseStake: Double) {
        val cleanBase = if (baseStake < 1.0) 1.0 else baseStake
        prefs.edit()
            .putString("api_key", apiKey.trim())
            .putString("model", model.trim().ifEmpty { "gemini-3.8-flash" })
            .putFloat("base_stake", cleanBase.toFloat())
            .apply()
        ensureToday()
        if (getState().losses == 0 && getState().trades == 0) {
            prefs.edit().putFloat("current_stake", cleanBase.toFloat()).apply()
        }
    }

    fun getApiKey(): String = prefs.getString("api_key", "") ?: ""
    fun getModel(): String = prefs.getString("model", "gemini-3.8-flash") ?: "gemini-3.8-flash"
    fun getBaseStake(): Double = prefs.getFloat("base_stake", 10f).toDouble()

    fun getState(): TradingState {
        ensureToday()
        return TradingState(
            trades = prefs.getInt("trades", 0),
            wins = prefs.getInt("wins", 0),
            losses = prefs.getInt("losses", 0),
            baseStake = getBaseStake(),
            currentStake = prefs.getFloat("current_stake", getBaseStake().toFloat()).toDouble(),
            isLocked = prefs.getBoolean("is_locked", false),
            lockReason = prefs.getString("lock_reason", "") ?: ""
        )
    }

    fun recordWin(): Pair<TradingState, String> {
        ensureToday()
        val s = getState()
        if (s.isLocked) return s to s.lockReason

        val newTrades = s.trades + 1
        val newWins = s.wins + 1
        val base = s.baseStake
        var locked = false
        var reason = ""
        var voiceMsg = "দারুণ দোস্ত! উইন হইছে। পরেরটার জন্য তৈরি হও!"

        if (newWins >= MAX_TRADES || newTrades >= MAX_TRADES) {
            locked = true
            reason = if (newWins >= MAX_TRADES) {
                "৩টা ট্রেডই প্রফিট! আজকের টার্গেট পূরণ।"
            } else {
                "আজকের ৩টা ট্রেড শেষ! নিয়ম মেনে এখন ক্লোজ কর।"
            }
            voiceMsg = "সাব্বাস দোস্ত! $reason আজকের মতো ট্রেডিং বন্ধ কর!"
        }

        prefs.edit()
            .putInt("trades", newTrades)
            .putInt("wins", newWins)
            .putFloat("current_stake", base.toFloat())
            .putBoolean("is_locked", locked)
            .putString("lock_reason", reason)
            .apply()

        return getState() to voiceMsg
    }

    fun recordLoss(): Pair<TradingState, String> {
        ensureToday()
        val s = getState()
        if (s.isLocked) return s to s.lockReason

        val newTrades = s.trades + 1
        val newLosses = s.losses + 1
        var nextStake = s.currentStake * 2.0
        var locked = false
        var reason = ""
        var voiceMsg: String

        if (newLosses >= MAX_LOSSES) {
            locked = true
            nextStake = s.baseStake
            reason = "আজকে ২টা লস হয়ে গেছে! হার্ড-লক চালু।"
            voiceMsg = "দোস্ত, ২টা লস হইছে! নিয়ম অনুযায়ী আজকের মতো সব বন্ধ। আর একটাও ট্রেড নিবি না!"
        } else if (newTrades >= MAX_TRADES) {
            locked = true
            nextStake = s.baseStake
            reason = "আজকের ৩টা ট্রেড শেষ! আর ট্রেড না।"
            voiceMsg = "দোস্ত, আজকের ৩টা ট্রেড হয়ে গেছে। এখন মার্কেট থেকে বের হয়ে যা!"
        } else {
            val stakeInt = if (nextStake % 1.0 == 0.0) nextStake.toInt().toString() else String.format(Locale.US, "%.1f", nextStake)
            voiceMsg = "কোনো চিন্তা নাই দোস্ত, একটা লস হইছে। পরের ট্রেডে ডাবল, মানে $stakeInt ডলার নিলে রিকভার হবে। একদম কনফার্ম সেটআপ ছাড়া নিস না!"
        }

        prefs.edit()
            .putInt("trades", newTrades)
            .putInt("losses", newLosses)
            .putFloat("current_stake", nextStake.toFloat())
            .putBoolean("is_locked", locked)
            .putString("lock_reason", reason)
            .apply()

        return getState() to voiceMsg
    }

    fun forceResetForDemo() {
        val base = getBaseStake()
        prefs.edit()
            .putString("session_date", todayString())
            .putInt("trades", 0)
            .putInt("wins", 0)
            .putInt("losses", 0)
            .putFloat("current_stake", base.toFloat())
            .putBoolean("is_locked", false)
            .putString("lock_reason", "")
            .apply()
    }
}
