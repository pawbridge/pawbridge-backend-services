package com.pawbridge.backend.community.internal.usage.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.pawbridge.backend.community.internal.usage.application.UsageClient
import com.pawbridge.backend.community.internal.usage.application.UsageRecord
import com.pawbridge.backend.community.internal.usage.application.UsageRecordStore
import org.springframework.jdbc.core.JdbcOperations
import java.sql.Timestamp
import java.time.Instant

class JdbcUsageRecordStore(private val jdbc: JdbcOperations, private val json: ObjectMapper) : UsageRecordStore {
    override fun insert(visitorHash: String?, client: UsageClient, records: List<UsageRecord>) {
        jdbc.batchUpdate(
            """
            INSERT INTO pawbridge_community.usage_record(
              occurred_at,visitor_hash,member_id,page_id,traffic,device,action,page,name,target_type,target_id,search_text,detail
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
            """.trimIndent(),
            records.map { record ->
                arrayOf<Any?>(
                    Timestamp.from(record.occurredAt),
                    visitorHash,
                    client.memberId,
                    record.pageId,
                    client.traffic.name,
                    client.device?.name,
                    record.action.name,
                    record.page,
                    record.name,
                    record.targetType,
                    record.targetId,
                    record.searchText,
                    json.writeValueAsString(record.detail),
                )
            },
        )
    }

    override fun countSince(visitorHash: String, since: Instant): Int =
        jdbc.queryForObject(
            "SELECT count(*) FROM pawbridge_community.usage_record WHERE visitor_hash=? AND occurred_at>=?",
            Int::class.javaObjectType,
            visitorHash,
            Timestamp.from(since),
        )!!

    override fun deleteBefore(before: Instant): Int =
        jdbc.update("DELETE FROM pawbridge_community.usage_record WHERE occurred_at<?", Timestamp.from(before))
}
