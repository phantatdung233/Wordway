package com.wordway.shared.core.cards

import com.wordway.shared.core.engine.EngineAskResult

/**
 * Resolves a concise Vietnamese vocabulary topic (e.g. "Ẩm thực", "Du lịch") for manually created
 * cards using either an active AI Engine result or a deterministic multilingual keyword classifier.
 */
internal object CardTopicClassifier {
    val CANONICAL_TOPICS: List<String> =
        listOf(
            "Ẩm thực",
            "Du lịch",
            "Công việc",
            "Học tập",
            "Công nghệ",
            "Sức khỏe",
            "Thiên nhiên",
            "Mua sắm",
            "Nhà cửa",
            "Giao thông",
            "Thể thao",
            "Giải trí",
            "Gia đình",
            "Đời sống",
        )

    private val keywordRules: List<Pair<String, List<String>>> =
        listOf(
            "Ẩm thực" to
                listOf(
                    "coffee",
                    "tea",
                    "latte",
                    "espresso",
                    "cake",
                    "bread",
                    "rice",
                    "noodle",
                    "soup",
                    "salad",
                    "fruit",
                    "apple",
                    "banana",
                    "orange",
                    "water",
                    "milk",
                    "juice",
                    "beer",
                    "wine",
                    "food",
                    "meal",
                    "breakfast",
                    "lunch",
                    "dinner",
                    "restaurant",
                    "cafe",
                    "kitchen",
                    "bowl",
                    "cup",
                    "spoon",
                    "fork",
                    "cà phê",
                    "trà",
                    "bánh",
                    "cơm",
                    "phở",
                    "bún",
                    "món",
                    "nước",
                    "sữa",
                    "trái cây",
                    "quán",
                    "nhà hàng",
                    "bếp",
                    "đồ ăn",
                    "thức uống",
                    "ramen",
                    "sushi",
                    "kimchi",
                    "croissant",
                    "baguette",
                    "thịt",
                    "cá",
                    "rau",
                    "trứng",
                ),
            "Du lịch" to
                listOf(
                    "passport",
                    "boarding pass",
                    "ticket",
                    "airport",
                    "hotel",
                    "luggage",
                    "suitcase",
                    "map",
                    "beach",
                    "mountain",
                    "tourist",
                    "trip",
                    "travel",
                    "flight",
                    "visa",
                    "museum",
                    "island",
                    "hộ chiếu",
                    "vé máy bay",
                    "sân bay",
                    "khách sạn",
                    "vali",
                    "hành lý",
                    "bản đồ",
                    "du lịch",
                    "bảo tàng",
                    "chuyến bay",
                ),
            "Giao thông" to
                listOf(
                    "bus",
                    "train",
                    "subway",
                    "metro",
                    "car",
                    "taxi",
                    "bike",
                    "bicycle",
                    "motorcycle",
                    "scooter",
                    "traffic",
                    "street",
                    "road",
                    "bridge",
                    "station",
                    "xe buýt",
                    "tàu",
                    "xe hơi",
                    "ô tô",
                    "xe máy",
                    "xe đạp",
                    "giao thông",
                    "đường",
                    "cầu",
                    "ga tàu",
                    "bến xe",
                    "ngã tư",
                    "đèn đỏ",
                ),
            "Công nghệ" to
                listOf(
                    "laptop",
                    "computer",
                    "keyboard",
                    "mouse",
                    "phone",
                    "smartphone",
                    "tablet",
                    "charger",
                    "cable",
                    "wifi",
                    "internet",
                    "software",
                    "code",
                    "server",
                    "app",
                    "camera",
                    "headphone",
                    "earbud",
                    "screen",
                    "monitor",
                    "máy tính",
                    "điện thoại",
                    "bàn phím",
                    "chuột",
                    "cáp sạc",
                    "tai nghe",
                    "màn hình",
                    "ứng dụng",
                    "mạng",
                    "công nghệ",
                    "máy ảnh",
                ),
            "Công việc" to
                listOf(
                    "office",
                    "meeting",
                    "project",
                    "deadline",
                    "report",
                    "contract",
                    "resume",
                    "interview",
                    "salary",
                    "manager",
                    "colleague",
                    "company",
                    "client",
                    "email",
                    "presentation",
                    "văn phòng",
                    "cuộc họp",
                    "dự án",
                    "báo cáo",
                    "hợp đồng",
                    "phỏng vấn",
                    "lương",
                    "đồng nghiệp",
                    "công ty",
                    "khách hàng",
                    "công việc",
                ),
            "Học tập" to
                listOf(
                    "book",
                    "notebook",
                    "pen",
                    "pencil",
                    "eraser",
                    "school",
                    "university",
                    "class",
                    "lesson",
                    "exam",
                    "homework",
                    "dictionary",
                    "teacher",
                    "student",
                    "library",
                    "study",
                    "sách",
                    "vở",
                    "sổ tay",
                    "bút",
                    "tẩy",
                    "trường",
                    "đại học",
                    "lớp",
                    "bài học",
                    "bài thi",
                    "bài tập",
                    "từ điển",
                    "giáo viên",
                    "học sinh",
                    "sinh viên",
                    "thư viện",
                    "học tập",
                ),
            "Sức khỏe" to
                listOf(
                    "doctor",
                    "hospital",
                    "clinic",
                    "medicine",
                    "pill",
                    "pharmacy",
                    "fever",
                    "headache",
                    "cough",
                    "sleep",
                    "health",
                    "nurse",
                    "dentist",
                    "vitamin",
                    "bác sĩ",
                    "bệnh viện",
                    "thuốc",
                    "nhà thuốc",
                    "sốt",
                    "đau đầu",
                    "ho",
                    "giấc ngủ",
                    "sức khỏe",
                    "y tá",
                    "nha sĩ",
                    "khám",
                ),
            "Thể thao" to
                listOf(
                    "football",
                    "soccer",
                    "basketball",
                    "tennis",
                    "badminton",
                    "swim",
                    "swimming",
                    "running",
                    "gym",
                    "yoga",
                    "stadium",
                    "ball",
                    "bóng đá",
                    "cầu lông",
                    "bơi",
                    "chạy bộ",
                    "thể thao",
                    "phòng tập",
                    "quả bóng",
                    "sân vận động",
                ),
            "Thiên nhiên" to
                listOf(
                    "tree",
                    "flower",
                    "leaf",
                    "plant",
                    "sun",
                    "rain",
                    "cloud",
                    "wind",
                    "river",
                    "lake",
                    "sea",
                    "ocean",
                    "forest",
                    "sky",
                    "moon",
                    "star",
                    "animal",
                    "dog",
                    "cat",
                    "bird",
                    "cây",
                    "hoa",
                    "lá",
                    "mặt trời",
                    "mưa",
                    "mây",
                    "gió",
                    "sông",
                    "hồ",
                    "biển",
                    "rừng",
                    "bầu trời",
                    "thiên nhiên",
                    "mèo",
                    "chó",
                    "chim",
                ),
            "Mua sắm" to
                listOf(
                    "shop",
                    "store",
                    "market",
                    "supermarket",
                    "mall",
                    "price",
                    "discount",
                    "receipt",
                    "cash",
                    "wallet",
                    "bag",
                    "shirt",
                    "shoes",
                    "jacket",
                    "glasses",
                    "watch",
                    "cửa hàng",
                    "chợ",
                    "siêu thị",
                    "giá",
                    "giảm giá",
                    "hóa đơn",
                    "tiền",
                    "ví",
                    "túi",
                    "áo",
                    "giày",
                    "kính",
                    "đồng hồ",
                    "mua sắm",
                ),
            "Nhà cửa" to
                listOf(
                    "house",
                    "home",
                    "apartment",
                    "room",
                    "bedroom",
                    "bathroom",
                    "sofa",
                    "chair",
                    "table",
                    "desk",
                    "bed",
                    "pillow",
                    "lamp",
                    "door",
                    "window",
                    "key",
                    "nhà",
                    "căn hộ",
                    "phòng",
                    "ghế",
                    "bàn",
                    "giường",
                    "gối",
                    "đèn",
                    "cửa",
                    "chìa khóa",
                ),
            "Giải trí" to
                listOf(
                    "movie",
                    "cinema",
                    "music",
                    "song",
                    "concert",
                    "game",
                    "guitar",
                    "piano",
                    "festival",
                    "hobby",
                    "phim",
                    "rạp",
                    "âm nhạc",
                    "bài hát",
                    "trò chơi",
                    "giải trí",
                ),
            "Gia đình" to
                listOf(
                    "family",
                    "mother",
                    "father",
                    "mom",
                    "dad",
                    "sister",
                    "brother",
                    "baby",
                    "friend",
                    "gia đình",
                    "mẹ",
                    "bố",
                    "ba",
                    "anh",
                    "chị",
                    "em",
                    "bạn bè",
                    "trẻ em",
                ),
        )

    fun buildClassificationPrompt(
        term: String,
        sense: String?,
    ): String {
        val topicsList = CANONICAL_TOPICS.joinToString(", ")
        val sensePart =
            sense
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { " ($it)" }
                .orEmpty()
        return "Phân loại từ vựng \"${term.trim()}$sensePart\" vào đúng 1 chủ đề ngắn bằng tiếng Việt " +
            "trong danh sách: $topicsList. Chỉ trả lời tên chủ đề ngắn (1-3 từ)."
    }

    fun extractTopicFromEngineResult(result: EngineAskResult.Success): String? {
        val fromCandidate = sanitizeTopic(result.cardCandidates.firstOrNull()?.topic)
        if (fromCandidate != null) return fromCandidate

        val combinedText =
            result.response.segments
                .joinToString(" ") { it.text }
                .trim()
        if (combinedText.isEmpty()) return null

        val lower = combinedText.lowercase()
        val matchedCanonical =
            CANONICAL_TOPICS.firstOrNull { topic ->
                lower.contains(topic.lowercase())
            }
        if (matchedCanonical != null) return matchedCanonical

        val firstLine = combinedText.lineSequence().firstOrNull()?.trim()
        return sanitizeTopic(firstLine)
    }

    fun classifyFallback(
        term: String,
        sense: String?,
    ): String {
        val haystack = "${term.trim()} ${sense?.trim().orEmpty()}".lowercase()
        if (haystack.isBlank()) return "Đời sống"

        for ((topic, keywords) in keywordRules) {
            if (keywords.any { kw -> containsTokenOrPhrase(haystack, kw) }) {
                return topic
            }
        }
        return "Đời sống"
    }

    private fun containsTokenOrPhrase(
        haystack: String,
        keyword: String,
    ): Boolean {
        val idx = haystack.indexOf(keyword)
        if (idx == -1) return false
        if (keyword.contains(' ')) return true
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val endIdx = idx + keyword.length
        val afterOk = endIdx == haystack.length || !haystack[endIdx].isLetterOrDigit()
        return beforeOk && afterOk
    }

    private fun sanitizeTopic(raw: String?): String? {
        val cleaned =
            raw
                ?.trim()
                ?.trim('"', '\'', '.', ':', ';', '!', '?')
                ?.replace(Regex("\\s+"), " ")
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        if (cleaned.length > 32) return null
        return CANONICAL_TOPICS.firstOrNull { it.equals(cleaned, ignoreCase = true) } ?: cleaned
    }
}
