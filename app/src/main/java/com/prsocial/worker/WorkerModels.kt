package com.prsocial.worker

enum class OrderAction(val apiValue: String) {
    FOLLOW("follow"),
    LIKE("like"),
    FOLLOW_AND_LIKE("follow_and_like");

    companion object {
        fun fromApi(raw: String?): OrderAction = when (raw?.trim()?.lowercase()) {
            "like" -> LIKE
            "follow_and_like", "both" -> FOLLOW_AND_LIKE
            else -> FOLLOW
        }
    }
}

data class WorkerConfig(
    val apiUrl: String,
    val apiKey: String,
    val activeIgUsername: String,
    val actionMode: OrderAction
)

data class WorkerOrder(
    val id: String,
    val targetUrl: String,
    val action: OrderAction,
    val igUsername: String
)

data class OrderCompletionPayload(
    val orderId: String,
    val igUsername: String,
    val action: String,
    val targetUrl: String,
    val finalUrl: String,
    val status: String,
    val reason: String,
    val completedAt: Long
)

data class SavedApiProfile(
    val label: String,
    val apiUrl: String,
    val apiKey: String
)
