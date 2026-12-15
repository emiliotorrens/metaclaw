package com.keonyrus.tupovision

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BridgeUrlTest {
  @Test
  fun httpsIsAlwaysFine() {
    assertNull(BridgeUrl.problem("https://my-pc.tailnet.ts.net:8443"))
    assertNull(BridgeUrl.problem("https://example.com"))
  }

  @Test
  fun httpOnlyToPrivateAddresses() {
    assertNull(BridgeUrl.problem("http://100.101.102.103:8791"))
    assertNull(BridgeUrl.problem("http://100.64.0.1:8791"))
    assertNull(BridgeUrl.problem("http://100.127.255.254:8791"))
    assertNull(BridgeUrl.problem("http://192.168.1.20:8791"))
    assertNull(BridgeUrl.problem("http://10.0.0.5:8791"))
    assertNull(BridgeUrl.problem("http://172.20.0.2:8791"))
    assertNull(BridgeUrl.problem("http://localhost:8791"))
    assertNull(BridgeUrl.problem(" http://100.101.102.103:8791/ "))
  }

  @Test
  fun httpToPublicOrNamedHostsIsRefused() {
    assertNotNull(BridgeUrl.problem("http://example.com:8791"))
    assertNotNull(BridgeUrl.problem("http://my-pc.tailnet.ts.net:8791"))
    assertNotNull(BridgeUrl.problem("http://100.128.0.1:8791"))
    assertNotNull(BridgeUrl.problem("http://100.63.255.255:8791"))
    assertNotNull(BridgeUrl.problem("http://8.8.8.8"))
    assertNotNull(BridgeUrl.problem("ftp://10.0.0.5"))
    assertNotNull(BridgeUrl.problem("not a url"))
  }
}
