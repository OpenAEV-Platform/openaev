package com.example.openaev_agent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentConfigUrlTest {

    @Test
    fun given_httpsOrHttpUrlWithHost_should_beValid() {
        assertTrue(AgentConfig.isValidServerUrl("https://openaev.example.com"))
        assertTrue(AgentConfig.isValidServerUrl("https://10.0.2.2:8080/"))
        assertTrue(AgentConfig.isValidServerUrl("http://localhost:8080"))
    }

    @Test
    fun given_urlWithoutHostOrWithAnotherScheme_should_beInvalid() {
        assertFalse(AgentConfig.isValidServerUrl(""))
        assertFalse(AgentConfig.isValidServerUrl("openaev.example.com"))
        assertFalse(AgentConfig.isValidServerUrl("https://"))
        assertFalse(AgentConfig.isValidServerUrl("ftp://openaev.example.com"))
        assertFalse(AgentConfig.isValidServerUrl("javascript:alert(1)"))
        assertFalse(AgentConfig.isValidServerUrl("https://exa mple.com"))
    }

    @Test
    fun given_urlWithSpacesAndTrailingSlash_should_normalize() {
        assertEquals("https://openaev.example.com", AgentConfig.normalizeServerUrl("  https://openaev.example.com/ "))
    }
}
