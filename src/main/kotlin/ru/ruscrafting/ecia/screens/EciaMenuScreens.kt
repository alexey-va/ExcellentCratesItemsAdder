package ru.ruscrafting.ecia.screens

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import ru.arc.menu.MenuElementId
import ru.arc.menu.MenuId
import ru.arc.paper.menu.PaperMenuClickHandler
import ru.arc.paper.menu.PaperMenuConfiguration
import ru.arc.paper.menu.PaperMenuContent
import ru.arc.paper.menu.PaperMenuEntry
import ru.arc.paper.menu.PaperMenuItemFactory
import ru.arc.paper.menu.PaperMenuItemRenderContext
import ru.arc.paper.menu.PaperMenuRuntime
import ru.arc.paper.menu.PaperMenuSession
import ru.arc.paper.menu.PaperMenuSessionResult
import ru.ruscrafting.ecia.inventory.NativeItemPayload
import ru.ruscrafting.ecia.journal.OpeningRecord
import ru.ruscrafting.ecia.roll.PoolSnapshot
import ru.ruscrafting.ecia.roll.RewardDefinition
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Collator
import java.util.Locale

/**
 * Typed actions emitted by ECIA screens. Page values are signed deltas:
 * `-1` means previous page and `+1` means next page. The open helpers apply
 * the delta to the core session before forwarding it to the owner.
 */
data class EciaMenuActions(
    val page: Page = Page { _, _ -> },
) {
    fun interface Page {
        fun invoke(menu: MenuId, delta: Int)
    }

}

/**
 * Paper inventory views for opening history and a frozen pool preview.
 * It only renders content and invokes typed callbacks;
 * durable opening mutations remain in the parent service.
 */
class EciaMenuScreens(
    private val configuration: PaperMenuConfiguration,
    private val nativeItems: NativeItemPayload = NativeItemPayload(),
    private val itemFactory: PaperMenuItemFactory = PaperMenuItemFactory(),
    private val caseNames: Map<String, String> = EciaMenuConfiguration.caseNames(configuration),
    private val caseNameFallback: String = EciaMenuConfiguration.caseNameFallback(configuration),
    private val labels: Map<String, String> = EciaMenuConfiguration.labels(configuration),
) {
    init {
        require(labels.keys.containsAll(EciaMenuConfiguration.requiredLabels)) { "Menu labels are incomplete" }
    }

    fun renderHistory(
        openings: List<OpeningRecord>,
        actions: EciaMenuActions = EciaMenuActions(),
        page: Int = 0,
    ): PaperMenuContent {
        val entries = openings.map { opening ->
            val reward = selectedRewardOrNull(opening)
            val rendered = preview(
                reward,
                "history-entry",
                values = mapOf(
                    "state" to stateLabel(opening.stage()),
                    "revision" to opening.revision().toString(),
                ),
            )
            PaperMenuEntry(
                item = rendered.item,
                enabled = false,
            )
        }
        return pagedContent(
            menu = EciaMenuConfiguration.HISTORY,
            title = darkTitle(label("title-history")),
            info = configured("history-info", mapOf("count" to openings.size.toString())),
            entries = entries,
            region = EciaMenuConfiguration.ENTRIES,
            actions = actions,
            page = page,
        )
    }

    fun renderPoolPreview(
        pool: PoolSnapshot,
        actions: EciaMenuActions = EciaMenuActions(),
        page: Int = 0,
        onRewardClick: ((RewardDefinition) -> Unit)? = null,
    ): PaperMenuContent {
        require(page >= 0) { "Menu page must not be negative" }
        val nameOrder = Collator.getInstance(Locale.forLanguageTag("ru")).apply {
            strength = Collator.SECONDARY
        }
        val totalWeight = pool.rewards().sumOf { it.weight().toBigDecimal() }
        val sortedRewards = pool.rewards().map { reward ->
            val rendered = preview(
                reward,
                "pool-reward",
                values = mapOf("weight" to weightShare(reward, totalWeight)),
            )
            PoolRewardPreview(
                reward = reward,
                item = rendered.item,
                name = PlainTextComponentSerializer.plainText()
                    .serialize(rendered.item.itemMeta.displayName() ?: Component.empty()).trim(),
                available = rendered.available,
            )
        }.sortedWith(compareByDescending<PoolRewardPreview> { it.reward.weight() }
            .thenComparator { left, right -> nameOrder.compare(left.name, right.name) }
            .thenBy { it.reward.id() })
        val capacity = poolPageCapacity()
        val lastPage = if (sortedRewards.isEmpty()) 0 else (sortedRewards.size - 1) / capacity
        val currentPage = page.coerceAtMost(lastPage)
        val entries = sortedRewards.drop(currentPage * capacity).take(capacity).map { visible ->
            PaperMenuEntry(
                item = visible.item,
                enabled = visible.available && onRewardClick != null,
                acceptedClicks = setOf(ClickType.LEFT),
                onClick = PaperMenuClickHandler { context ->
                    if (context.event.click == ClickType.LEFT) onRewardClick?.invoke(visible.reward)
                },
            )
        }
        val previous = currentPage > 0
        val next = currentPage < lastPage
        val paginated = lastPage > 0
        return PaperMenuContent(
            title = darkTitle(label("title-pool", "crate" to caseName(pool.crateId()))),
            elements = if (paginated) mapOf(
                element("previous") to actionEntry("previous", previous) {
                    if (previous) actions.page.invoke(EciaMenuConfiguration.POOL_PREVIEW, -1)
                },
                element("next") to actionEntry("next", next) {
                    if (next) actions.page.invoke(EciaMenuConfiguration.POOL_PREVIEW, 1)
                },
            ) else emptyMap(),
            regions = buildMap {
                put(EciaMenuConfiguration.REWARDS, entries)
                if (paginated) put(EciaMenuConfiguration.FOOTER,
                    List(7) { PaperMenuEntry(background(), enabled = false) })
            },
        )
    }

    fun openHistory(
        runtime: PaperMenuRuntime,
        player: Player,
        openings: List<OpeningRecord>,
        actions: EciaMenuActions = EciaMenuActions(),
    ): PaperMenuSession = openPaged(runtime, player, EciaMenuConfiguration.HISTORY, EciaMenuConfiguration.ENTRIES,
        openings.size, actions) { effective, page ->
        renderHistory(openings, effective, page)
    }

    fun openPoolPreview(
        runtime: PaperMenuRuntime,
        player: Player,
        pool: PoolSnapshot,
        actions: EciaMenuActions = EciaMenuActions(),
        onRewardClick: ((RewardDefinition) -> Unit)? = null,
    ): PaperMenuSession {
        val capacity = poolPageCapacity()
        val lastPage = if (pool.rewards().isEmpty()) 0 else (pool.rewards().size - 1) / capacity
        var page = 0
        lateinit var reopen: () -> PaperMenuSession
        reopen = {
            val menu = poolPreviewMenu(pool.rewards().size, page)
            val effective = actions.copy(page = EciaMenuActions.Page { id, delta ->
                val target = (page + delta).coerceIn(0, lastPage)
                if (target == page) return@Page
                page = target
                reopen()
                actions.page.invoke(id, delta)
            })
            runtime.open(player, menu) { renderPoolPreview(pool, effective, page, onRewardClick) }
        }
        return reopen()
    }

    internal fun poolPreviewMenu(entryCount: Int, page: Int): MenuId {
        require(entryCount >= 0) { "Menu entry count must not be negative" }
        require(page >= 0) { "Menu page must not be negative" }
        val capacity = poolPageCapacity()
        val lastPage = if (entryCount == 0) 0 else (entryCount - 1) / capacity
        val currentPage = page.coerceAtMost(lastPage)
        val visible = (entryCount - currentPage * capacity).coerceIn(0, capacity)
        val rewardRows = maxOf(1, (visible + 8) / 9)
        return if (lastPage == 0) EciaMenuConfiguration.singlePagePreview(rewardRows)
        else EciaMenuConfiguration.poolPreview(rewardRows + 1)
    }

    private fun poolPageCapacity(): Int = configuration.catalog
        .require(EciaMenuConfiguration.poolPreview(4))
        .region(EciaMenuConfiguration.REWARDS)
        .size

    private fun openPaged(
        runtime: PaperMenuRuntime,
        player: Player,
        menu: MenuId,
        region: ru.arc.menu.MenuRegionId,
        entryCount: Int,
        actions: EciaMenuActions,
        content: (EciaMenuActions, Int) -> PaperMenuContent,
    ): PaperMenuSession {
        val capacity = configuration.catalog.require(menu).region(region).size
        val lastPage = if (entryCount == 0) 0 else (entryCount - 1) / capacity
        var page = 0
        lateinit var session: PaperMenuSession
        val effective = actions.copy(
            page = EciaMenuActions.Page { id, delta ->
                val target = (page + delta).coerceIn(0, lastPage)
                if (target == page) return@Page
                page = target
                val result = session.setPage(page)
                if (result != PaperMenuSessionResult.UNCHANGED && result != PaperMenuSessionResult.NO_PAGINATION) {
                    actions.page.invoke(id, delta)
                }
            },
        )
        session = runtime.open(player, menu) { content(effective, page) }
        return session
    }

    private fun pagedContent(
        menu: MenuId,
        title: Component,
        info: ItemStack,
        entries: List<PaperMenuEntry>,
        region: ru.arc.menu.MenuRegionId,
        actions: EciaMenuActions,
        page: Int,
        menuBackground: ItemStack? = background(),
    ): PaperMenuContent {
        require(page >= 0) { "Menu page must not be negative" }
        val capacity = configuration.catalog.require(menu).region(region).size
        val lastPage = if (entries.isEmpty()) 0 else (entries.size - 1) / capacity
        val elements = linkedMapOf(
            element("info") to PaperMenuEntry(info, enabled = false),
        )
        if (page > 0) elements[element("previous")] = actionEntry("previous") { actions.page.invoke(menu, -1) }
        if (page < lastPage) elements[element("next")] = actionEntry("next") { actions.page.invoke(menu, 1) }
        return PaperMenuContent(
            title = title,
            background = menuBackground,
            elements = elements,
            regions = mapOf(region to entries),
        )
    }

    private fun actionEntry(template: String, action: () -> Unit): PaperMenuEntry = PaperMenuEntry(
        item = configured(template),
        onClick = PaperMenuClickHandler { action() },
    )

    private fun actionEntry(template: String, enabled: Boolean, action: () -> Unit): PaperMenuEntry = PaperMenuEntry(
        item = configured(template),
        enabled = enabled,
        onClick = PaperMenuClickHandler { if (enabled) action() },
    )

    private fun configured(
        template: String,
        values: Map<String, String> = emptyMap(),
        flags: Set<String> = emptySet(),
    ): ItemStack = itemFactory.create(
        configuration.template(ru.arc.menu.MenuTemplateId.of(template)),
        PaperMenuItemRenderContext(values.mapValues { (_, value) -> Component.text(value) }, flags, emptyMap()),
    )

    private fun background(): ItemStack = itemFactory.create(
        configuration.template(ru.arc.menu.MenuTemplateId.of("background")),
        Component.text(" "),
        emptyList(),
    )

    private fun preview(
        reward: RewardDefinition?,
        fallbackTemplate: String,
        values: Map<String, String> = emptyMap(),
        flags: Set<String> = emptySet(),
    ): Preview {
        val styled = configured(fallbackTemplate, values, flags)
        val decoded = reward?.let { current ->
            runCatching { nativeItems.items(current.previewPayload()).firstOrNull() }.getOrNull()
        }
        if (decoded == null) return Preview(configured("unavailable"), available = false)

        val styleMeta = styled.itemMeta
        val item = decoded.clone()
        val hasNativeName = item.itemMeta.hasDisplayName()
        item.editMeta { meta ->
            if (!hasNativeName) styleMeta.displayName()?.let(meta::displayName)
            meta.displayName()?.let { meta.displayName(it.decoration(TextDecoration.ITALIC, false)) }
            val nativeLore = meta.lore().orEmpty()
            val menuLore = styleMeta.lore().orEmpty()
            val description = nativeLore.dropWhile(::blankLine).dropLastWhile(::blankLine)
            val context = menuLore.dropWhile(::blankLine).dropLastWhile(::blankLine)
            val lore = buildList {
                if (description.isNotEmpty() || context.isNotEmpty()) add(Component.empty())
                addAll(description)
                if (description.isNotEmpty() && context.isNotEmpty()) add(Component.empty())
                addAll(context)
            }
            meta.lore(lore.map { it.decoration(TextDecoration.ITALIC, false) })
        }
        return Preview(item, available = true)
    }

    private fun blankLine(line: Component): Boolean =
        PlainTextComponentSerializer.plainText().serialize(line).isBlank()

    private fun selectedRewardOrNull(opening: OpeningRecord): RewardDefinition? =
        opening.selectedRewardId().takeIf(String::isNotEmpty)?.let { id ->
            opening.offers().firstOrNull { it.id() == id }
        }

    private fun element(id: String) = MenuElementId.of(id)

    private fun caseName(crateId: String): String = caseNames[crateId.lowercase(Locale.ROOT)] ?: caseNameFallback

    private fun darkTitle(text: String): Component = Component.text(text, NamedTextColor.DARK_GRAY)
        .decoration(TextDecoration.BOLD, false)
        .decoration(TextDecoration.ITALIC, false)

    private fun weightShare(reward: RewardDefinition, totalWeight: BigDecimal): String {
        val percent = reward.weight().toBigDecimal().movePointRight(2)
            .divide(totalWeight, 2, RoundingMode.HALF_UP)
        if (percent.signum() == 0) return "<0,01%"
        return percent.stripTrailingZeros().toPlainString().replace('.', ',') + "%"
    }

    private fun stateLabel(stage: OpeningRecord.Stage): String = when (stage) {
        OpeningRecord.Stage.RESERVED -> label("status-reserved")
        OpeningRecord.Stage.CHOOSING -> label("status-choosing")
        OpeningRecord.Stage.MAIL -> label("status-mail")
        OpeningRecord.Stage.DELIVERING -> label("status-delivering")
        OpeningRecord.Stage.DELIVERED -> label("status-delivered")
        OpeningRecord.Stage.EXPIRED -> label("status-expired")
        OpeningRecord.Stage.REVIEW -> label("status-review")
        OpeningRecord.Stage.ABORTED -> label("status-aborted")
    }

    private fun label(key: String, vararg values: Pair<String, String>): String =
        values.fold(requireNotNull(labels[key]) { "Missing menu label '$key'" }) { text, (name, value) ->
            text.replace("<$name>", value)
        }

    private data class PoolRewardPreview(
        val reward: RewardDefinition,
        val item: ItemStack,
        val name: String,
        val available: Boolean,
    )

    private data class Preview(val item: ItemStack, val available: Boolean)
}
