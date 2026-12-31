package com.pawbridge.backend.community.internal.post.application

import com.pawbridge.backend.community.support.postPageReader
import com.pawbridge.backend.community.support.userNicknameQuery
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test

class ListPostsForAdminTest {
    @Test
    fun `정렬된 페이지가 있을 때__조회하면__이름을 한 번에 읽어 채우고 전체 개수를 보존한다`() {
        // given
        val order = PostPageReader.Order("createdAt", false, false)
        val request = PostPageReader.Request(1, 2, listOf(order))
        val rows = listOf(post(1, 7), post(2, 8), post(3, 7))
        val calls = ArrayList<Collection<Long>>()
        val users = userNicknameQuery { ids ->
            calls.add(ids)
            mapOf(7L to "초코맘", 8L to "보리아빠")
        }
        val query = ListPostsForAdmin(
            postPageReader { r ->
                assertThat(r).isSameAs(request)
                PostPageReader.Slice(rows, 41)
            },
            users,
        )

        // when
        val page = query.read(request)

        // then
        assertThat(page.total()).isEqualTo(41)
        assertThat(page.content()).extracting<Long> { it.postId }.containsExactly(1L, 2L, 3L)
        assertThat(page.content()).extracting<String?> { it.authorNickname }.containsExactly("초코맘", "보리아빠", "초코맘")
        assertThat(page.content().first().imageUrls).containsExactly("same", null, "same")
        assertThat(calls).containsExactly(listOf(7L, 8L))
    }

    @Test
    fun `페이지가 비었거나 실패할 때__조회하면__닉네임을 요청하지 않고 실패를 빈 성공으로 바꾸지 않는다`() {
        // given
        val request = PostPageReader.Request(4, 20, listOf())
        val users = userNicknameQuery { throw AssertionError() }
        val failure = IllegalStateException("synthetic")

        // when
        val emptyPage = ListPostsForAdmin(postPageReader { PostPageReader.Slice(listOf(), 41) }, users).read(request)
        val thrown = assertThatThrownBy {
            ListPostsForAdmin(postPageReader { throw failure }, users).read(request)
        }

        // then
        assertThat(emptyPage).isEqualTo(ListPostsForAdmin.Page(listOf(), 41))
        thrown.isSameAs(failure)
    }

    @Test
    fun `이름을 읽지 못할 때__조회하면__기본 이름으로 가리지 않고 예외를 전파한다`() {
        // given
        val request = PostPageReader.Request(0, 20, listOf())
        val failure = IllegalStateException("synthetic")
        val query = ListPostsForAdmin(postPageReader { PostPageReader.Slice(listOf(post(1, 7)), 1) }, userNicknameQuery { throw failure })

        // when
        val thrown = catchThrowable { query.read(request) }

        // then
        assertThat(thrown).isSameAs(failure)
    }

    private fun post(id: Long, author: Long): PostSnapshot =
        PostSnapshot(id, author, "title", "content", "REPORT", listOf("same", null, "same"), null, null)
}
