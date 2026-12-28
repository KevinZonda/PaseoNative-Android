package com.kevinzonda.paseo

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import com.kevinzonda.paseo.design.I
import org.junit.Assert.*
import org.junit.Test

class PaseoIconsTest {
    @Test fun allLazyPathsParseAndCache() {
        val getters = I::class.java.declaredMethods.filter {
            it.name.startsWith("get") && it.returnType == ImageVector::class.java && it.parameterCount == 0
        }
        assertTrue(getters.isNotEmpty())
        for (getter in getters) {
            val vector = getter.invoke(I) as ImageVector
            assertSame(vector, getter.invoke(I))
            val paths = (vector.root[0] as VectorPath).pathData
            assertTrue(vector.name, paths.isNotEmpty())
        }
    }

    @Test fun searchHandleStartsRelativeToTheViewportInsteadOfTheCircle() {
        val path = (I.Search.root[0] as VectorPath).pathData
        val handle = path.indexOf(PathNode.RelativeMoveTo(21f, 21f))
        assertTrue(handle > 0)
        assertEquals(PathNode.MoveTo(0f, 0f), path[handle - 1])
        assertEquals(PathNode.RelativeLineTo(-4.3f, -4.3f), path[handle + 1])
    }
}
