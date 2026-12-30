package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class FriendshipTest {
    @Test fun onlyNewConfirmedMutualRoundsDeserveCongratulations() {
        val round = "2027-01-01"
        val status = friendJson("resultRoundId" to round, "eligible" to true)
        for (state in listOf("none","ready","computing","empty","expired")) {
            assertFalse(congratulateMutual(status.put("resultState",state), ""))
        }
        status.put("resultState","matched")
        assertFalse(congratulateMutual(status, null)) // 首次同步不重播历史结果
        assertTrue(congratulateMutual(status, ""))
        assertFalse(congratulateMutual(status, "2026-12-25", visible = false))
        assertTrue(congratulateMutual(status, "2026-12-25"))
        assertFalse(congratulateMutual(status, round))
        assertFalse(congratulateMutual(status, "2027-01-08"))
        assertFalse(congratulateMutual(status.put("paused",true), ""))
        status.put("paused",false).put("eligible",false)
        assertFalse(congratulateMutual(status, ""))
        status.put("eligible",true).remove("resultRoundId")
        assertFalse(congratulateMutual(status, ""))
    }

    @Test fun questionnaireResumesAtGapsAndSavesOnlyTwoAnsweredPriorities() {
        val items=(1..10).map { friendJson("id" to "q$it", "dimension" to "d${it%2}",
            "core" to (it<=8), "group" to if(it<=8) "认识一下" else "校园日常") }
        val answers=friendJson("q1" to 0, "q3" to 2)
        assertEquals(1,firstFriendGap(items,answers))
        assertTrue(friendGroupEnd(items,3))
        assertTrue(friendGroupEnd(items,7))
        assertFalse(friendGroupEnd(items,8))
        val marked=listOf("q2","q3","q1","q3")
        assertEquals(listOf("q3","q1"),friendPriorities(answers,marked))
        answers.put("q2",1)
        assertEquals(listOf("q2","q3"),friendPriorities(answers,marked))
        assertTrue(friendExtraQuestions(items,answers,8).isEmpty())
        (4..8).forEach { answers.put("q$it",0) }
        assertEquals(listOf(8,9),friendExtraQuestions(items,answers,8))
        answers.put("q9",0)
        assertEquals(listOf(9),friendExtraQuestions(items,answers,8))
        items[9].put("weekly",false)
        assertTrue(friendExtraQuestions(items,answers,8).isEmpty())
        assertEquals(9,firstFriendGap(items,answers))
        answers.put("q10",0)
        assertTrue(friendExtraQuestions(items,answers,8).isEmpty())
        assertEquals(10,firstFriendGap(items,answers))
    }

    @Test fun openingSuggestionsUseOnlyCurrentlyPublicConversationFields() {
        val conversation=friendJson("commonActivities" to org.json.JSONArray().put(friendJson("name" to "跑步")),
            "peer" to friendJson("interests" to org.json.JSONArray().put("摄影")),
            "weeklyAnswer" to "散步", "messages" to "私人对话")
        val tips=friendOpeners(conversation)
        assertEquals(3,tips.distinct().size)
        assertTrue(tips[0].contains("跑步"))
        assertTrue(tips[1].contains("摄影"))
        assertTrue(tips[2].contains("散步"))
        conversation.remove("peer")
        conversation.remove("weeklyAnswer")
        val fresh=friendOpeners(conversation)
        assertEquals(3,fresh.distinct().size)
        assertFalse(fresh.any { it.contains("摄影") || it.contains("散步") || it.contains("私人对话") })
    }

    @Test fun cachedFriendPreviewCannotSurviveAnAccessChange() {
        assertFalse(canPreviewFriend(null,3,3))
        assertTrue(canPreviewFriend(friendJson("eligible" to true),3,3))
        assertFalse(canPreviewFriend(friendJson("eligible" to false),3,3))
        assertFalse(canPreviewFriend(friendJson("eligible" to true,"paused" to true),3,3))
        assertFalse(canPreviewFriend(null,3,4))
    }

    @Test fun registrationNeedsFourAnswersAcrossTwoDimensions() {
        val items=(1..5).map{friendJson("id" to "q$it","dimension" to if(it==5)"pace" else "values")}
        val answers=friendJson("q1" to 0,"q2" to 0,"q3" to 1)
        assertFalse(enoughFriendAnswers(items,answers))
        assertFalse(enoughFriendAnswers(items,answers.put("q4",2)))
        assertTrue(enoughFriendAnswers(items,answers.put("q5",1)))
    }

    @Test fun onlyRetryTransientFailuresInForeground() {
        assertEquals(4000L, friendRetryDelay(java.io.IOException(), true, 0))
        assertEquals(8000L, friendRetryDelay(ApiError(503), true, 1))
        assertEquals(60000L, friendRetryDelay(ApiError(429), true, 20))
        assertNull(friendRetryDelay(java.io.IOException(), false, 0))
        assertNull(friendRetryDelay(ApiError(401), true, 0))
        assertNull(friendRetryDelay(ApiError(403), true, 0))
    }

    @Test fun avatarOnlyReadsBoundedInlineJpeg() {
        assertEquals("AQID", friendPhotoPayload("data:image/jpeg;base64,AQID"))
        assertNull(friendPhotoPayload("avatar_01"))
        assertNull(friendPhotoPayload("https://example.org/photo.jpg"))
        assertNull(friendPhotoPayload("data:image/png;base64,AQID"))
        assertNull(friendPhotoPayload("data:image/jpeg;base64," + "A".repeat(32768)))
    }

    @Test fun explicitChoiceBeatsDefaults() {
        assertEquals("any", matchGender("friendship", "female", null))
        assertEquals("female", matchGender("partner", "female", null))
        assertEquals("male", matchGender("combined", "female", null))
        assertEquals("any", matchGender("combined", "female", "any"))
        assertEquals("any", matchGender("combined", "", null))
    }

    @Test fun noSharedArchiveOrPersonalFieldsInItsName() {
        val key = friendshipFile("alice", "me")
        assertNotEquals(key, friendshipFile("bob", "me"))
        assertNotEquals(key, friendshipFile("alice", "outbox"))
        assertFalse(key.contains("alice"))
    }

    @Test fun modelKeyOnlyGoesToConfirmedHttpsHost() {
        assertTrue(compatibleModelUrl("https://example.org/v1/chat/completions"))
        listOf("http://example.org", "https://user@example.org", "file:///private", "https://",
            "https://example.org/token?key=secret", "https://a.com#part").forEach { assertFalse(compatibleModelUrl(it)) }
    }

    @Test fun invitationOriginSeparateFromOtherFeatures() {
        val id = "75ea0ccd-654c-419c-a749-49cb0cf7db10"
        assertEquals(invitationOrigin(id), invitationOrigin(id))
        assertNotEquals(invitationOrigin(id), "2026-12-25")
    }

    @Test fun invitationTimesUseCampusClockAndRejectInvalidDates() {
        val ms = requireNotNull(inviteMillis("2026-12-25","20:00"))
        assertEquals("2026-12-25T12:00:00Z", java.time.Instant.ofEpochMilli(ms).toString())
        assertEquals("2026-12-25 20:00", friendDate(ms,"yyyy-MM-dd HH:mm"))
        assertNull(inviteMillis("2027-02-29","20:00"))
        assertNull(inviteMillis("2027-01-01","26:00"))
    }

    @Test fun userCanRemovePreviouslySelectedDaysAndTags() {
        val initial = listOf("6:afternoon","2027-01-01:evening")
        assertEquals(listOf("2027-01-01:evening"),initial.toggleItem("6:afternoon"))
        assertEquals(initial,initial.toggleItem("7:evening").toggleItem("7:evening"))
        assertEquals(emptyList<String>(),listOf("真诚").toggleItem("真诚"))
    }

    @Test fun portraitTraitsHaveExplicitDestinations() {
        assertEquals("partner",traitGroup("activityGoals"))
        assertEquals("partner",traitGroup("pace"))
        assertEquals("friendship",traitGroup("values"))
        assertEquals("",traitGroup("interests"))
        assertFalse(friendSources.containsKey("schoolLogin"))
        assertFalse(friendSources.containsKey("messages"))
    }

    @Test fun currentChatOnlySuppressesItsOwnForegroundNotification() {
        assertFalse(shouldNotifyFriend("message","a","a",true))
        assertTrue(shouldNotifyFriend("message","b","a",true))
        assertTrue(shouldNotifyFriend("message","a","a",false))
        assertTrue(shouldNotifyFriend("invitation","a","a",true))
    }
}
