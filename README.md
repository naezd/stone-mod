# Ghost Stone 3.0
Client-side Fabric mod for Minecraft 1.21.1 (works with Sodium).

Press K to open the menu. Tabs:
- Blocks: set any block (modded too) to Normal, Transparent or Highlight, with a colour for highlights.
- Entities: every entity type, with a live "nearby" view showing count, distance and custom names. Highlight any of them.
- NPCs: villagers, traders and modded NPCs (detected by id and by the game's NPC marker).
- Dropped items: highlight a specific item, or "Any dropped item".

Highlighted entities and items glow through walls and can show name labels with distance.
Settings are saved in config/ghoststone.json.

- G: toggle invisible blocks
- H: toggle outlines of invisible blocks
- J: toggle block glow
- L: toggle entity and item glow
- K: open the menu

Build: `gradle build` (JDK 21) -> build/libs/ghost-stone-3.0.0.jar
