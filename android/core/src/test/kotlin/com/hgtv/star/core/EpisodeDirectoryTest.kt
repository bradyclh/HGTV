// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EpisodeDirectoryTest {
    /** `multi_video_detail/v1`：分集包在剧集 ID 那一层底下，按 `vid_index` 排序。 */
    @Test fun multiVideoDetailReadsTheSeriesEntryInOrder() {
        val body = """{"code":0,"data":{"123":{"video_data":{"video_list":[
            {"vid":"30","vid_index":3},{"vid":"10","vid_index":1},{"vid":"20","vid_index":2}]}}}}"""
        assertEquals(listOf("10", "20", "30"), EpisodeDirectory.parseMultiVideoDetail(body, "123", 3))
    }

    /** 没有剧集 ID 那一层时直接读 `data.video_data`。 */
    @Test fun multiVideoDetailAcceptsFlatData() {
        val body = """{"code":0,"data":{"video_data":{"video_list":[{"vid":"1","vid_index":1}]}}}"""
        assertEquals(listOf("1"), EpisodeDirectory.parseMultiVideoDetail(body, "999", 1))
    }

    /** 业务码非 0、集数不足都要抛出，让 [ContentRepository.detail] 换下一个来源。 */
    @Test fun multiVideoDetailRejectsErrorsAndShortLists() {
        assertThrows(IOException::class.java) {
            EpisodeDirectory.parseMultiVideoDetail("""{"code":110001,"message":"未知异常"}""", "1", 1)
        }
        assertThrows(IOException::class.java) {
            EpisodeDirectory.parseMultiVideoDetail("""{"code":0,"data":{"1":{"video_data":{"video_list":[{"vid":"5","vid_index":1}]}}}}""", "1", 2)
        }
    }
}
