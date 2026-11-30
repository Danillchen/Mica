package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidVersionProviderTests {
    @Test fun parsesMarkedReleaseOnly() {
        val marked = """<span itemProp="softwareVersion">26.42.0</span>"""
        assertEquals("26.42.0", parseAndroidRelease("1.2.3 $marked $marked"))
        assertNull(parseAndroidRelease("""<span>26.42.0</span>"""))
        assertNull(parseAndroidRelease(marked + marked.replace("26.42.0", "27.0.0")))
    }
}
