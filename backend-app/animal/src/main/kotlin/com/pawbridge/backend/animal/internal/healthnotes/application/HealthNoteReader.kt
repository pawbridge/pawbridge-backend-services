package com.pawbridge.backend.animal.internal.healthnotes.application

/** 공고 글에서 건강 표현을 찾는 쪽. 실패하면 [HealthNotesUnavailableException]을 던진다. */
fun interface HealthNoteReader {
    fun read(notice: String, species: String): List<HealthExpression>
}
