package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

// 直接渲染食物详情实际使用的纯展示组件，不读写网络、账户或真实数据库。
class FoodDetailGeometryTest {
    @get:Rule val compose = createComposeRule()

    private fun DpRect.boxHeight(): Dp = bottom - top

    private fun DpRect.boxWidth(): Dp = right - left

    private fun render(
        widthDp: Dp = 390.dp,
        fontScale: Float = 1f,
        configWidthDp: Int = 390,
        header: @Composable () -> Unit = {},
        content: @Composable () -> Unit
    ) {
        compose.setContent {
            val baseDensity = LocalDensity.current
            val config = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = configWidthDp
            }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(baseDensity.density, fontScale)
            ) {
                FitTheme {
                    Column(Modifier.width(widthDp).testTag("food_detail_root")) {
                        // 与 Page 一致，只滚动正文。窄屏查看换算卡后仍应能直接点击页头。
                        header()
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            content()
                        }
                    }
                }
            }
        }
    }

    private fun chocolateMainRows() = listOf(
        FoodDetailMetric("热量（大卡）", "492"),
        FoodDetailMetric("蛋白质（g）", "4.8"),
        FoodDetailMetric("脂肪（g）", "28.4"),
        FoodDetailMetric("碳水化合物（g）", "54.2"),
        FoodDetailMetric("钠（mg）", "62")
    )

    @Test fun presetChocolateRegularGeometryAndSpacingStayConsistent() {
        var favorite by mutableStateOf(false)
        var copies = 0
        render(header = {
            PageHeader("食物详情", back = true, onBack = {}, bottomGap = 8.dp) {
                FoodDetailFavoriteButton(favorite) { favorite = !favorite }
            }
        }) {
            Box(Modifier.padding(start = PageGutter, end = PageGutter, top = 4.dp, bottom = 32.dp)) {
                FoodDetailContent(
                    name = "巧克力",
                    cooking = "熟重",
                    servingDescription = "1块 ＝ 12g",
                    preset = true,
                    archived = false,
                    category = "零食甜品",
                    servingText = foodDetailServingText(100.0, "g"),
                    referenceNote = false,
                    aliases = emptyList(),
                    mainRows = chocolateMainRows(),
                    giValue = "49",
                    groups = emptyList(),
                    raw = "100",
                    onRawChange = {},
                    unit = "g",
                    portionName = "块",
                    portions = false,
                    totalText = "共 100g",
                    onSelectUnit = {},
                    onSelectPortion = {},
                    onCopy = { copies++ }
                )
            }
        }

        val root = compose.onNodeWithTag("food_detail_root").getUnclippedBoundsInRoot()
        val fav = compose.onNodeWithTag("food_detail_favorite").getUnclippedBoundsInRoot()
        assertTrue("收藏按钮触控宽应 ≥ 48dp，实际 ${fav.boxWidth()}", fav.boxWidth() >= 48.dp)
        assertTrue("收藏按钮触控高应 ≥ 48dp，实际 ${fav.boxHeight()}", fav.boxHeight() >= 48.dp)
        assertTrue("收藏按钮不应超出 48dp 撑高页头，实际 ${fav.boxHeight()}", fav.boxHeight() <= 49.dp)

        val title = compose.onNodeWithText("食物详情").getUnclippedBoundsInRoot()
        val hero = compose.onNodeWithTag("food_detail_hero").getUnclippedBoundsInRoot()
        val mainCard = compose.onNodeWithTag("food_detail_section_主要营养").getUnclippedBoundsInRoot()
        val giCard = compose.onNodeWithTag("food_detail_section_升糖指数（GI）").getUnclippedBoundsInRoot()
        val converter = compose.onNodeWithTag("food_detail_converter").getUnclippedBoundsInRoot()
        val copy = compose.onNodeWithTag("food_detail_copy_action").getUnclippedBoundsInRoot()

        assertTrue("标题应位于名称卡片之上", title.bottom <= hero.top)
        assertTrue("名称卡片应位于主要营养之上", hero.bottom <= mainCard.top)
        assertTrue("主要营养应位于升糖指数之上", mainCard.bottom <= giCard.top)
        assertTrue("升糖指数应位于营养换算之上", giCard.bottom <= converter.top)
        assertTrue("营养换算应位于复制入口之上", converter.bottom <= copy.top)

        val heroToMain = mainCard.top - hero.bottom
        val mainToGi = giCard.top - mainCard.bottom
        val giToConverter = converter.top - giCard.bottom
        assertTrue("名称到主要营养间距应接近 12dp，实际 $heroToMain", abs(heroToMain.value - 12f) <= 1.5f)
        assertTrue("主要营养到 GI 间距应接近 12dp，实际 $mainToGi", abs(mainToGi.value - 12f) <= 1.5f)
        assertTrue("GI 到换算间距应接近 12dp，实际 $giToConverter", abs(giToConverter.value - 12f) <= 1.5f)

        val mainRows = listOf("热量（大卡）", "蛋白质（g）", "脂肪（g）", "碳水化合物（g）", "钠（mg）")
            .map { compose.onNodeWithTag("food_detail_row_主要营养_$it").getUnclippedBoundsInRoot() }
        mainRows.forEach { row ->
            assertTrue("营养行高度应 ≥ 39dp，实际 ${row.boxHeight()}", row.boxHeight() >= 39.dp)
            assertTrue("营养行不应越过右边界", row.right <= root.right + 0.5.dp)
        }
        val rowSteps = mainRows.zipWithNext { a, b -> b.top - a.top }
        // 旧端 587 dpi 下同款巧克力的五行文字顶边相距 655 px，四段平均约 44.6 dp。
        rowSteps.forEach { step ->
            assertTrue("相邻营养行步距应接近 44.6dp，实际 $step", abs(step.value - 44.6f) <= 2f)
        }
        assertTrue("各营养行步距应均匀", rowSteps.maxOf { it.value } - rowSteps.minOf { it.value } <= 1.5f)
        assertTrue("主营养首行应紧随分区标题之下", mainRows.first().top >= compose.onNodeWithTag("food_detail_title_主要营养").getUnclippedBoundsInRoot().bottom)

        compose.onNodeWithText("492").assertIsDisplayed()
        compose.onNodeWithText("熟重").assertIsDisplayed()
        compose.onNodeWithText("1块 ＝ 12g").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("常用份").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertTrue("首屏常用份只显示标题和换算关系", converter.boxHeight() < 100.dp)
        compose.onNodeWithText("编辑").assertDoesNotExist()
        compose.onNodeWithText("删除").assertDoesNotExist()

        val afterScroll = compose.onNodeWithTag("food_detail_favorite").getUnclippedBoundsInRoot()
        assertEquals("滚动换算卡时收藏按钮应固定在页头", fav, afterScroll)
        compose.onNodeWithContentDescription("收藏").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("取消收藏").assertExists().assertIsDisplayed()

        assertTrue("复制入口触控高应 ≥ 48dp，实际 ${copy.boxHeight()}", copy.boxHeight() >= 48.dp)
        compose.onNodeWithTag("food_detail_copy_action").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, copies) }
    }

    @Test fun presetWithReferenceNoteKeepsNutritionAndGiSectionsAligned() {
        render {
            Box(Modifier.padding(horizontal = PageGutter)) {
                FoodDetailContent(
                    name = "MM巧克力*", preset = true, archived = false, category = "零食甜品",
                    servingText = foodDetailServingText(100.0, "g"), referenceNote = true, aliases = emptyList(),
                    mainRows = chocolateMainRows(), giValue = "49", groups = emptyList(),
                    raw = "100", onRawChange = {}, unit = "g", portionName = null,
                    portions = false, totalText = "共 100g",
                    onSelectUnit = {}, onSelectPortion = {}, onCopy = {}
                )
            }
        }

        // 字体度量随系统版本而变。检查实际文本边界之间的留白，逐项按屏幕密度取整。
        fun singleLine(text: String): DpRect {
            val node = compose.onNodeWithText(text)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals("$text 应显示为一行", 1, layouts.single().lineCount)
            return node.getUnclippedBoundsInRoot()
        }
        fun distance(label: String, actual: Dp, expected: Dp) = with(compose.density) {
            assertEquals("$label 应为 $expected，实际 $actual", expected.roundToPx(), actual.roundToPx())
        }

        val hero = compose.onNodeWithTag("food_detail_hero").getUnclippedBoundsInRoot()
        val name = singleLine("MM巧克力*")
        val meta = listOf("来源：系统预置（只读）", "零食甜品", "以下数值均为每 100g", "营养数据来自公开资料补全，供参考")
            .map(::singleLine)
        distance("名称卡上内边距", name.top - hero.top, 19.dp)
        (listOf(name) + meta).zipWithNext { a, b ->
            distance("名称与各行说明间距", b.top - a.bottom, 8.dp)
        }
        distance("名称卡下内边距", hero.bottom - meta.last().bottom, 19.dp)

        val mainCard = compose.onNodeWithTag("food_detail_section_主要营养").getUnclippedBoundsInRoot()
        val giCard = compose.onNodeWithTag("food_detail_section_升糖指数（GI）").getUnclippedBoundsInRoot()
        val main = compose.onNodeWithTag("food_detail_title_主要营养").getUnclippedBoundsInRoot()
        val gi = compose.onNodeWithTag("food_detail_title_升糖指数（GI）").getUnclippedBoundsInRoot()
        val rows = chocolateMainRows().map {
            compose.onNodeWithTag("food_detail_row_主要营养_${it.label}").getUnclippedBoundsInRoot()
        }
        distance("名称卡到主要营养卡间距", mainCard.top - hero.bottom, 12.dp)
        distance("主要营养标题上内边距", main.top - mainCard.top, 16.dp)
        distance("主要营养标题到首行间距", rows.first().top - main.bottom, 7.dp)
        rows.forEach { distance("营养行高度", it.boxHeight(), 44.dp) }
        rows.zipWithNext { a, b -> distance("营养行分隔线高度", b.top - a.bottom, 0.5.dp) }
        distance("主要营养卡下内边距", mainCard.bottom - rows.last().bottom, 8.dp)
        distance("主要营养卡到 GI 卡间距", giCard.top - mainCard.bottom, 12.dp)
        distance("GI 标题上内边距", gi.top - giCard.top, 16.dp)
        compose.onNodeWithText("g").assertDoesNotExist()
        compose.onNodeWithText("试算").performScrollTo().assertHasClickAction().performClick()
        compose.onNodeWithText("g").performScrollTo().assertIsSelected()
        compose.onNodeWithText("共 100g").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("food_detail_copy_action").performScrollTo().assertIsDisplayed()
    }

    @Test fun narrowLargeFontKeepsRowsConverterAndActionsReachableWithoutOverlap() {
        var raw by mutableStateOf("100")
        var portions by mutableStateOf(false)
        var unitClicks = 0
        var portionClicks = 0
        var primaryClicks = 0
        var deleteClicks = 0

        render(widthDp = 320.dp, fontScale = 1.5f, configWidthDp = 320) {
            Column(Modifier.padding(horizontal = PageGutter, vertical = 12.dp)) {
                FoodDetailContent(
                    name = "黑巧克力礼盒装（高可可脂未调温烘焙原料）",
                    preset = false,
                    archived = false,
                    category = "烘焙与糖果甜品类",
                    servingText = foodDetailServingText(100.0, "g"),
                    referenceNote = true,
                    aliases = listOf("纯黑巧", "高脂可可块", "苦味巧克力"),
                    mainRows = chocolateMainRows(),
                    giValue = "49",
                    groups = listOf(
                        FoodDetailGroup("矿物质", listOf(FoodDetailMetric("膳食纤维与可溶性糖（g）", "10.8")))
                    ),
                    raw = raw,
                    onRawChange = { raw = it },
                    unit = "g",
                    portionName = "一大块",
                    portions = portions,
                    totalText = "共 100g",
                    onSelectUnit = {
                        unitClicks++
                        portions = false
                    },
                    onSelectPortion = {
                        portionClicks++
                        portions = true
                    },
                    onCopy = {}
                )
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .heightIn(min = ButtonHeight),
                propagateMinConstraints = true
            ) {
                FoodDetailActionBar(
                    primaryText = "编辑",
                    onPrimary = { primaryClicks++ },
                    onDelete = { deleteClicks++ }
                )
            }
        }

        val root = compose.onNodeWithTag("food_detail_root").getUnclippedBoundsInRoot()
        compose.onNodeWithTag("food_detail_row_矿物质_膳食纤维与可溶性糖（g）").performScrollTo()
        val label = compose.onNodeWithText("膳食纤维与可溶性糖（g）", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val value = compose.onNodeWithText("10.8", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("窄屏大字下标签与数值不应水平重叠", label.right <= value.left + 0.5.dp)
        assertTrue("窄屏大字下数值不应越出屏幕右边界", value.right <= root.right + 0.5.dp)

        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("试算").performScrollTo().performClick()
        // 先滚动到换算卡片底部，再在同一滚动位置下比较输入框与单位按钮坐标。
        val portionChip = compose.onNodeWithText("一大块").performScrollTo()
        val unitChip = compose.onNodeWithText("g")
        val input = compose.onNode(hasSetTextAction())
        val inputBounds = input.getUnclippedBoundsInRoot()
        val unitBounds = unitChip.getUnclippedBoundsInRoot()
        val portionBounds = portionChip.getUnclippedBoundsInRoot()
        assertTrue("窄屏大字下输入框与单位钮不应垂直重叠", inputBounds.bottom <= unitBounds.top + 0.5.dp)
        assertTrue("窄屏大字下两个单位钮不应相互重叠",
            unitBounds.right <= portionBounds.left + 0.5.dp || unitBounds.bottom <= portionBounds.top + 0.5.dp)
        assertTrue("单位钮右边界应在容器内", portionBounds.right <= root.right + 0.5.dp)

        input.performScrollTo().performTextReplacement("50")
        portionChip.performScrollTo().performClick()
        portionChip.assertIsSelected()
        unitChip.performScrollTo().performClick()
        unitChip.assertIsSelected()
        compose.onNodeWithTag("food_detail_copy_action").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("50", raw)
            assertEquals(1, portionClicks)
            assertEquals(1, unitClicks)
        }

        // 先滚动到操作栏底部，再在同一滚动位置下比较主按钮与删除按钮坐标。
        val delete = compose.onNodeWithTag("food_detail_delete").performScrollTo()
        val primary = compose.onNodeWithTag("food_detail_primary")
        val primaryBounds = primary.getUnclippedBoundsInRoot()
        val deleteBounds = delete.getUnclippedBoundsInRoot()
        assertTrue("窄屏大字下主按钮与删除按钮不应重叠", primaryBounds.bottom <= deleteBounds.top + 0.5.dp)
        assertTrue("主按钮高度应 ≥ 54dp", primaryBounds.boxHeight() >= ButtonHeight)
        assertTrue("删除按钮高度应 ≥ 54dp", deleteBounds.boxHeight() >= ButtonHeight)
        assertTrue("主按钮应在容器宽度内", primaryBounds.right <= root.right + 0.5.dp)
        assertTrue("删除按钮应在容器宽度内", deleteBounds.right <= root.right + 0.5.dp)

        primary.performScrollTo().performClick()
        delete.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, primaryClicks)
            assertEquals(1, deleteClicks)
        }
    }

    @Test fun servingTrialKeepsInputWhenFoldedAndRegularActionsShareOneLine() {
        var raw by mutableStateOf("100")
        render {
            Column(Modifier.padding(horizontal = PageGutter)) {
                FoodDetailConverterCard(
                    raw = raw, onRawChange = { raw = it }, unit = "ml", portionName = "瓶",
                    portions = false, totalText = "共 ${raw}ml",
                    onSelectUnit = {}, onSelectPortion = {}, servingDescription = "1瓶 ＝ 250ml"
                )
                FoodDetailActionBar("编辑", onPrimary = {}, onDelete = {})
            }
        }
        val edit = compose.onNodeWithTag("food_detail_primary").getUnclippedBoundsInRoot()
        val delete = compose.onNodeWithTag("food_detail_delete").getUnclippedBoundsInRoot()
        assertTrue(delete.right < edit.left)
        assertTrue(abs((edit.top - delete.top).value) < 1f)
        listOf(edit, delete).forEach { assertTrue(abs(it.boxHeight().value - 48f) < 1f) }
        compose.onNodeWithText("1瓶 ＝ 250ml").assertIsDisplayed()
        compose.onNodeWithText("试算").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("150")
        compose.onNodeWithText("收起").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("调整试算").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("150")
        compose.onNodeWithText("共 150ml").performScrollTo().assertIsDisplayed()
    }

    @Test fun missingValuesKeepMainRowsAndHideEmptyOptionalSections() {
        render {
            Box(Modifier.padding(horizontal = PageGutter, vertical = 12.dp)) {
                FoodDetailContent(
                    name = "未测食品*",
                    preset = true,
                    archived = true,
                    category = "",
                    servingText = "请选择有效份量",
                    referenceNote = true,
                    aliases = emptyList(),
                    mainRows = listOf(
                        FoodDetailMetric("热量（大卡）", "—"),
                        FoodDetailMetric("蛋白质（g）", "—"),
                        FoodDetailMetric("脂肪（g）", "—"),
                        FoodDetailMetric("碳水化合物（g）", "—"),
                        FoodDetailMetric("钠（mg）", "—")
                    ),
                    giValue = null,
                    groups = emptyList(),
                    raw = "",
                    onRawChange = {},
                    unit = "g",
                    portionName = null,
                    portions = false,
                    totalText = null,
                    onSelectUnit = {},
                    onSelectPortion = {},
                    onCopy = {}
                )
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .heightIn(min = ButtonHeight),
                propagateMinConstraints = true
            ) {
                FoodDetailActionBar(
                    primaryText = "复制为自定义",
                    onPrimary = {},
                    onDelete = {}
                )
            }
        }

        compose.onNodeWithText("已下架").assertIsDisplayed()
        compose.onNodeWithText("预置已下架，可以复制一份留用或移除。").assertIsDisplayed()
        compose.onNodeWithText("营养数据来自公开资料补全，供参考").assertIsDisplayed()
        compose.onNodeWithText("请选择有效份量").assertIsDisplayed()
        compose.onAllNodesWithText("—").assertCountEquals(5)
        compose.onNodeWithText("升糖指数（GI）").assertDoesNotExist()
        compose.onNodeWithTag("food_detail_copy_action").assertDoesNotExist()
        compose.onNodeWithText("共 ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("编辑").assertDoesNotExist()
        compose.onNodeWithTag("food_detail_primary").performScrollTo().assertTextContains("复制为自定义")
        compose.onNodeWithTag("food_detail_delete").performScrollTo().assertIsDisplayed()
    }
}
