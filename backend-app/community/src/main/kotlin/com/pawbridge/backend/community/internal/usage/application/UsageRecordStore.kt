package com.pawbridge.backend.community.internal.usage.application

import java.time.Instant

interface UsageRecordStore {
    fun insert(visitorHash: String?, client: UsageClient, records: List<UsageRecord>)

    fun countSince(visitorHash: String, since: Instant): Int

    fun deleteVisitor(visitorHash: String): Int

    fun clearSearchTextBefore(before: Instant): Int

    fun deleteMachinesBefore(before: Instant): Int

    fun deleteBefore(before: Instant): Int
}
