package dev.iptvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.ByteArrayInputStream

class ParserTest {

    @Test fun m3uAttributesAndHeader() {
        val m3u = """
            ﻿#EXTM3U url-tvg="http://a/epg.xml.gz,http://b/epg.xml" x-tvg-url="http://a/epg.xml.gz"
            #EXTINF:-1 tvg-id="bbc1.uk" tvg-name="BBC One" tvg-logo="http://l/bbc.png" group-title="UK, General" tvg-chno="101",BBC One HD
            http://s/live/1.m3u8
            #EXTINF:-1,No Attrs, With Comma
            #EXTGRP:News
            #EXTVLCOPT:http-user-agent=MyUA
            #EXTVLCOPT:http-referrer=http://ref/
            http://s/2.ts
            #EXTINF:-1 group-title="Movies",Some Film
            http://s/movie/u/p/9.mkv
            #EXTINF:-1 tvg-name="Kodi",Kodi Style
            http://s/3.m3u8|User-Agent=Kodi%2F20&Referer=http://r/
        """.trimIndent()
        val r = M3uParser.parse(m3u.reader().buffered())
        assertEquals(listOf("http://a/epg.xml.gz", "http://b/epg.xml"), r.epgUrls)
        assertEquals(3, r.channels.size) // VOD skipped
        val a = r.channels[0]
        assertEquals("BBC One HD", a.name)
        assertEquals("UK, General", a.group)
        assertEquals("bbc1.uk", a.tvgId)
        assertEquals(101, a.number)
        assertEquals("http://l/bbc.png", a.logo)
        val b = r.channels[1]
        assertEquals("No Attrs, With Comma", b.name)
        assertEquals("News", b.group)
        assertEquals("MyUA", b.userAgent)
        assertEquals("http://ref/", b.referrer)
        assertNull(b.number)
        val c = r.channels[2]
        assertEquals("http://s/3.m3u8", c.url)
        assertEquals("Kodi/20", c.userAgent)
        assertEquals("http://r/", c.referrer)
    }

    @Test fun xmltvTimes() {
        assertEquals(1732645800000L, XmltvParser.parseTime("20241126183000 +0000"))
        assertEquals(1732645800000L, XmltvParser.parseTime("20241126193000 +0100"))
        assertEquals(1732645800000L, XmltvParser.parseTime("20241126133000 -0500"))
        assertEquals(1732645800000L, XmltvParser.parseTime("20241126183000"))
        assertEquals(1732645800000L, XmltvParser.parseTime("202411261830"))
        assertEquals(XmltvParser.INVALID, XmltvParser.parseTime("garbage"))
        assertEquals(951782400000L, XmltvParser.parseTime("20000229000000 +0000")) // leap day
    }

    @Test fun xmltvStream() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE tv SYSTEM "xmltv.dtd">
            <tv generator-info-name="x">
              <channel id="BBC1.uk"><display-name>BBC One</display-name><display-name lang="en">BBC 1</display-name><icon src="x"/></channel>
              <programme start="20241126180000 +0000" stop="20241126183000 +0000" channel="BBC1.uk">
                <title lang="en">News &amp; Weather</title><sub-title>S</sub-title>
                <desc>Latest.</desc><credits><actor>A</actor></credits><category>News</category>
              </programme>
              <programme start="20241126183000 +0000" channel="BBC1.uk"><title>No stop</title></programme>
            </tv>""".trimIndent()
        val chans = ArrayList<Pair<String, List<String>>>()
        val progs = ArrayList<List<Any?>>()
        XmltvParser(KXmlParser()).parse(ByteArrayInputStream(xml.toByteArray()), object : XmltvParser.Sink {
            override fun channel(id: String, names: List<String>) { chans += id to names }
            override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?) {
                progs += listOf(channel, start, stop, title, desc)
            }
        })
        assertEquals(listOf("BBC1.uk" to listOf("BBC One", "BBC 1")), chans)
        assertEquals(2, progs.size)
        assertEquals(listOf("BBC1.uk", 1732644000000L, 1732645800000L, "News & Weather", "Latest."), progs[0])
        assertEquals(1732645800000L + 30 * 60_000L, progs[1][2])
    }

    @Test fun epgMatching() {
        assertEquals(EpgMapper.norm("BBC One HD"), EpgMapper.norm("UK: BBC One [FHD]"))
        assertEquals("bbcone", EpgMapper.norm("BBC One (UK) 4K"))
        val ids = setOf("bbc1.uk", "itv.uk")
        val names = mapOf("bbcone" to "bbc1.uk", "itv1" to "itv.uk")
        assertEquals("bbc1.uk", EpgMapper.resolve("BBC1.UK", null, "x", ids, names))
        assertEquals("itv.uk", EpgMapper.resolve(null, null, "UK | ITV1 HD", ids, names))
        assertEquals("missing.id", EpgMapper.resolve("Missing.ID", null, "Nope", ids, names))
        assertNull(EpgMapper.resolve(null, null, "Nope", ids, names))
    }
}
