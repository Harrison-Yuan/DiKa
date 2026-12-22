package com.dika.app.ui.settings

import com.dika.app.data.remote.OpenRouterModel
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelPinOrderTest {

    private fun model(id: String) = OpenRouterModel(id = id, name = id, pricingPrompt = 0.0)

    @Test
    fun `pins recommended models first in fixed order without duplicates`() {
        val input = listOf(
            model("a"),
            model("deepseek-reasoner"),
            model("b"),
            model("deepseek-chat"),
            model("c"),
        )
        val result = pinRecommendedModels(input)
        assertEquals(
            listOf(
                "deepseek-chat",
                "deepseek-reasoner",
                "a",
                "b",
                "c",
            ),
            result.map { it.id },
        )
    }

    @Test
    fun `leaves order unchanged when no recommended models are present`() {
        val input = listOf(model("a"), model("b"), model("c"))
        val result = pinRecommendedModels(input)
        assertEquals(listOf("a", "b", "c"), result.map { it.id })
    }

    @Test
    fun `models without a fixed price go last in their own order`() {
        // Endpoints that report no price (DeepSeek) get -1 per token (-1e6 per million): sorted
        // by price they would come before the pinned rows, so they are placed last instead.
        val input = listOf(
            OpenRouterModel(id = "unpriced-a", name = "Unpriced A", pricingPrompt = -1.0),
            OpenRouterModel(id = "unpriced-b", name = "Unpriced B", pricingPrompt = -1.0),
            model("deepseek-chat"),
            OpenRouterModel(id = "a", name = "a", pricingPrompt = 0.1),
            OpenRouterModel(id = "b", name = "b", pricingPrompt = 2.0),
        )
        val result = pinRecommendedModels(input)
        assertEquals(
            listOf("deepseek-chat", "a", "b", "unpriced-a", "unpriced-b"),
            result.map { it.id },
        )
    }

    @Test
    fun `price label shows a dash for a model without a fixed price`() {
        assertEquals("—", modelPriceLabel(-1.0))
        assertEquals("FREE", modelPriceLabel(0.0))
        assertEquals("%.2f\$/M".format(1.5), modelPriceLabel(1.5))
    }

    @Test
    fun `pins single present recommended model first without duplicating`() {
        val input = listOf(model("a"), model("deepseek-reasoner"), model("b"))
        val result = pinRecommendedModels(input)
        assertEquals(
            listOf("deepseek-reasoner", "a", "b"),
            result.map { it.id },
        )
    }
}
