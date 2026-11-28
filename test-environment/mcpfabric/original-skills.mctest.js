test("original Borya skills screen is open in a real lab client", async ({ step }) => {
  await step("check the selected integrated world", async () => {
    const result = await mc.get_screen();
    const screen = result.data ?? result;
    expect(screen.inWorld).toBe(true);
    expect(screen.lastWorldId).toBe("sp:Borya B01 Test");
    expect(screen.title).toBe("Borya's skills");
  });
  await step("read player state through the bridge", async () => {
    const result = await mc.get_self();
    const player = result.data ?? result;
    expect(player.dimension).toBe("minecraft:overworld");
    expect(player.health).toBeGreaterThan(0);
  });
});
