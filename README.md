# Ghost Stone 3.1.1
Client-side Fabric mod for Minecraft 1.21.1 (works with Sodium).

Press K to open the menu. Tabs:
- Blocks: set any block (modded too) to Normal, Transparent or Highlight, with a colour for highlights.
- Entities: every entity type, with a live "nearby" view showing count, distance and custom names.
- NPCs: villagers, traders and modded NPCs.
- Dropped items: highlight a specific item, or "Any dropped item".
- Hunt gifts: the CobbleMoon Christmas hunt gifts (common, rare, legendary). These are not real entities,
  so Ghost Stone reads the CobbleMoon mod's own list of gifts. Does nothing if that mod is absent.

Highlighted things glow through walls and can show name labels with distance.
Settings are saved in config/ghoststone.json.

- G: invisible blocks, H: outlines, J: block glow, L: entity/item/gift glow, K: menu

Build: `gradle build` (JDK 21) -> build/libs/ghost-stone-3.1.1.jar
