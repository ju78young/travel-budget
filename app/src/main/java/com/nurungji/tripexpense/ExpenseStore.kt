package com.nurungji.tripexpense

import android.content.Context

/** 앱 상태 저장. 예전 상태가 깨져 있으면 빈 장부로 안전하게 시작한다. */
class ExpenseStore(context: Context) {
    private val prefs = context.getSharedPreferences("trip_expense_calc", Context.MODE_PRIVATE)

    fun load(): TripBook = try {
        TripBook.parse(prefs.getString(KEY, null))
    } catch (t: Throwable) {
        TripBook()
    }

    fun save(book: TripBook) {
        prefs.edit().putString(KEY, book.serialize()).apply()
    }

    companion object {
        private const val KEY = "state_v1"
    }
}
