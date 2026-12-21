package com.cwfgw.testing

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.ImageNameSubstitutor

class TestcontainersRegistrySpec : FunSpec({
    listOf("postgres:18-alpine", "testcontainers/ryuk:0.14.0").forEach { image ->
        test("$image resolves off Docker Hub") {
            val resolved = ImageNameSubstitutor.instance().apply(DockerImageName.parse(image))

            resolved.asCanonicalNameString() shouldBe "mirror.gcr.io/$image"
        }
    }
})
