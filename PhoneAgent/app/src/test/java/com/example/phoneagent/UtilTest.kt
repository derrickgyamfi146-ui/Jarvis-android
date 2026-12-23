package com.example.phoneagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UtilTest {
    @Test fun urlGuardAllowsHttpsAndLocalhostOnly() {
        assertNull(UrlGuard.check("https://api.anthropic.com"))
        assertNull(UrlGuard.check("http://localhost:11434/v1"))
        assertNull(UrlGuard.check("http://127.0.0.1:8080"))
        assertNotNull(UrlGuard.check("http://api.example.com"))
        assertNotNull(UrlGuard.check("https://user:password@api.example.com"))
        assertNotNull(UrlGuard.check("https://api.example.com?api_key=secret"))
        assertNotNull(UrlGuard.check("not a url"))
    }
    @Test fun memoryRejectsSecrets() {
        assertNull(MemoryRules.validate("My dentist is Dr Lee"))
        assertNotNull(MemoryRules.validate("my password is hunter2"))
        assertNotNull(MemoryRules.validate("card 4111 1111 1111 1111"))
        assertNotNull(MemoryRules.validate(""))
        assertNotNull(MemoryRules.validate("x".repeat(301)))
    }
    @Test fun parsesJsonFromChattyReplies() {
        val o = Util.parseJson("Sure!\n```json\n{\"a\":1}\n```")
        assertEquals(1, o?.optInt("a"))
        assertNull(Util.parseJson("no json here"))
    }
    @Test fun ignoresThoughtAndOnlyShowsAskUserQuestion() {
        val raw = """{"thought":"private reasoning","action":{"type":"ask_user","question":"Which app?"}}"""
        assertEquals("Which app?", Util.safeChatText(raw))
    }
    @Test fun hidesUnexecutedActionsFromChat() {
        val raw = """{"thought":"save a note","action":{"type":"remember","text":"hello"}}"""
        assertEquals("", Util.safeChatText(raw))
    }
    @Test fun parsesNestedJsonWithBracesInsideStrings() {
        val raw = """prefix ```json
{"action":{"type":"done","summary":"Use {braces} safely"}}
```"""
        assertEquals("Use {braces} safely", Util.safeChatText(raw))
    }
}
