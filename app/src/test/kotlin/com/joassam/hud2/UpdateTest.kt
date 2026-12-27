package com.joassam.hud2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateTest {
    private fun r(tag: String, name: String = "a.apk", draft: Boolean = false) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":true,"assets":[{"name":"$name","url":"https://x/$tag","size":5}]}"""

    @Test fun newest() {
        val j = "[" + listOf(r("trial-99"), r("v9"), r("v10"), r("v11", "a.txt"), r("v12", draft = true), r("v1.5")).joinToString(",") + "]"
        assertEquals(10, Update.newest(j, 2)!!.code)       // 숫자로 비교하고, 다른 이름은 무시
        assertEquals("https://x/v10", Update.newest(j, 9)!!.url)
        assertNull(Update.newest(j, 10))
        assertNull(Update.newest("[" + r("v102") + "]", 200))
    }
}
