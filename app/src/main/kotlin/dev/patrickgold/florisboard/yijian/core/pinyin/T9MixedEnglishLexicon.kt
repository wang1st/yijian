/*
 * Copyright (C) 2026 The yijian Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.yijian.core.pinyin

/**
 * Curated high-frequency English & tech vocabulary for seamless mixed Chinese/English typing
 * directly inside the 9-key T9 keypad without switching to QWERTY.
 */
object T9MixedEnglishLexicon {
    data class Word(val display: String, val digits: String, val weight: Int)

    private val RAW_WORDS = listOf(
        // Everyday chat & abbreviations
        "OK" to 90, "AI" to 92, "App" to 88, "WiFi" to 92, "VPN" to 88, "VIP" to 84,
        "PPT" to 86, "PDF" to 86, "URL" to 80, "API" to 86, "APK" to 84, "CEO" to 80,
        "KPI" to 80, "OKR" to 78, "HR" to 76, "PM" to 74, "QA" to 72, "UI" to 78, "UX" to 76,
        "GDP" to 78, "NBA" to 80, "KTV" to 80, "ATM" to 76, "GPS" to 78, "DIY" to 78,
        "SOS" to 76, "FAQ" to 74, "BTW" to 72, "ASAP" to 74, "FYI" to 72, "ETA" to 70,
        // Hardware & tech (everyday PC/phone terms)
        "CPU" to 88, "GPU" to 88, "SSD" to 88, "HDD" to 80, "RAM" to 84, "ROM" to 82,
        "USB" to 88, "BIOS" to 88, "SATA" to 86, "NVMe" to 84, "PCIe" to 82, "HDMI" to 84,
        "LED" to 80, "OLED" to 84, "LCD" to 78, "NFC" to 82, "OTA" to 80, "SIM" to 80,
        "RGB" to 78, "FPS" to 82, "DPI" to 78, "HDR" to 80, "NAS" to 80, "LAN" to 76,
        // Platforms, devices & AI products
        "iOS" to 88, "Mac" to 86, "iPad" to 88, "iPhone" to 92, "MacBook" to 88, "AirPods" to 84,
        "Android" to 90, "Windows" to 88, "Linux" to 88, "Ubuntu" to 82,
        "Google" to 92, "Gemini" to 94, "ChatGPT" to 92, "OpenAI" to 88, "DeepSeek" to 92,
        "Claude" to 88, "Cursor" to 84, "GitHub" to 90, "Docker" to 86, "Chrome" to 88,
        "Safari" to 82, "WeChat" to 86, "Alipay" to 80, "TikTok" to 84, "YouTube" to 88,
        "Twitter" to 82, "Telegram" to 84, "Discord" to 82, "Notion" to 84, "Figma" to 82,
        "Excel" to 88, "Word" to 84, "Email" to 86, "Gmail" to 86, "Zoom" to 82, "Slack" to 80,
        "Apple" to 88, "Huawei" to 84, "Xiaomi" to 84, "Samsung" to 84, "Tesla" to 84,
        "Intel" to 84, "AMD" to 84, "Nvidia" to 86, "Sony" to 82, "Lenovo" to 80, "ASUS" to 82,
        // Programming & engineering
        "Python" to 90, "Java" to 86, "Kotlin" to 88, "Swift" to 82, "Rust" to 82, "React" to 84,
        "Node" to 80, "HTML" to 82, "CSS" to 80, "JSON" to 84, "SQL" to 84, "HTTP" to 82,
        "SSH" to 82, "Git" to 84, "Bug" to 84, "Demo" to 84, "Beta" to 82, "Pro" to 84,
        "Max" to 82, "Mini" to 82, "Plus" to 82, "Ultra" to 84, "Code" to 82, "Test" to 82,
        "Fix" to 78, "Link" to 80, "File" to 78, "Mode" to 78, "Copy" to 78, "Save" to 78,
        "Login" to 80, "Token" to 82, "Cloud" to 82, "Server" to 82, "Prompt" to 84, "Agent" to 84,
        "Model" to 82, "Voice" to 80, "Audio" to 78, "Video" to 80, "Photo" to 78,
        // Common English conversational words
        "Hello" to 86, "Hi" to 80, "Bye" to 82, "Yes" to 82, "No" to 76, "Good" to 84,
        "Nice" to 84, "Cool" to 84, "Sorry" to 86, "Thanks" to 86, "Thank" to 82, "Please" to 84,
        "Happy" to 82, "Love" to 84, "Time" to 78, "Work" to 78, "Home" to 78, "Team" to 80,
        "Plan" to 78, "Idea" to 80, "Check" to 80, "Done" to 80, "Ready" to 80, "Start" to 80,
        "Stop" to 78, "Next" to 78, "Back" to 78, "Open" to 78, "Close" to 78, "Help" to 80,
        "Info" to 78, "Note" to 78, "List" to 78, "Game" to 82, "Music" to 80, "Coffee" to 82,
    )

    private val entries: List<Word> = RAW_WORDS.mapNotNull { (display, weight) ->
        val d = T9KeyMap.pinyinToDigits(display)
        if (d.length >= 2) Word(display, d, weight) else null
    }

    private val byExactDigits: Map<String, List<Word>> = entries
        .groupBy { it.digits }
        .mapValues { (_, list) -> list.sortedByDescending { it.weight } }

    /** Returns exact T9 matches (e.g. `"436464"` -> `Gemini`, `"2467"` -> `BIOS`). */
    fun exactMatches(digits: String): List<Word> = byExactDigits[digits].orEmpty()

    /** Returns prefix matches when typing a 3+ digit English word (e.g. `"4364"` -> `Gemini`). */
    fun prefixMatches(digits: String, limit: Int = 3): List<Word> {
        if (digits.length < 3 || digits.length > 10) return emptyList()
        val matches = ArrayList<Word>(limit)
        for (w in entries) {
            if (w.digits.length > digits.length && w.digits.startsWith(digits)) {
                matches.add(w)
            }
        }
        if (matches.isEmpty()) return emptyList()
        matches.sortWith(compareByDescending<Word> { it.weight }.thenBy { it.digits.length })
        return matches.take(limit)
    }
}
