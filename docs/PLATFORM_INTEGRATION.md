# CubedStrike 平台特化与内容模组接入指南

本文档说明如何通过 `:api` 与 `PlatformSpecializedRegistry` 为 CubedStrike 接入平台级实现（如 NeoForge 服务端桥接）或游戏内容模组实现（如 TaCZ、LRTactical）。

---

## 1. 模块与打包边界

仓库采用三部分结构（保留根项目 Sponge 插件 `src/` 不变）：

| 模块 | 职责 | 打包规则 |
| --- | --- | --- |
| `:api` | 零平台依赖的共享接口、不可变事件模型与静态注册中心 `PlatformSpecializedRegistry` | 产物 `CubedStrike-API-0.0.1.jar`；同时由根项目直接合并打入 `CubedStrike-0.0.1.jar` |
| 根项目（Sponge 插件） | 核心玩法状态机、配置、GUI、计分板，以及所有扩展点的 **Base 默认实现** | `implementation(project(":api"))`，并打包 `:api` classes |
| `:neoforge` | NeoForge 21.1.268 服务端桥接 Mod，提供 **GamePlatform 实现** | `compileOnly(project(":api"))`，**绝不打包 `:api`** |

> **关键约束**：运行时必须保证 JVM 中只存在**唯一一份** `org.cubedstrike.api.PlatformSpecializedRegistry` 类（由宿主 `CubedStrike-0.0.1.jar` 提供）。任何外部桥接 Mod 都应只对 `:api` 使用 `compileOnly`，避免打包副本导致双份静态注册表。

---

## 2. 优先级仲裁与加载时机解耦

`org.cubedstrike.api.PlatformSpecializedRegistry` 是一个**纯静态、线程安全的中心注册表**，不依赖 `CubedStrikePlugin` 实例是否已初始化。

### 三层优先级常量（数值越小，优先级越高）

```java
// 生效优先级顺序：BASE < GAMEPLATFORM < GAMECONTENT
PlatformSpecializedRegistry.IMPL_PRIORITY_BASE         = 2000; // Sponge 默认基础实现 / 空实现
PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM = 1000; // 游戏平台实现（如 NeoForge）
PlatformSpecializedRegistry.IMPL_PRIORITY_GAMECONTENT  = 500;  // 内容模组实现（如 TaCZ / LRTactical）
```

- **消除加载顺序影响**：无论高优先级实现先注册还是低优先级实现先注册，注册表始终自动选出数值最小的 Provider 作为唯一 `active` 实例，并在切换时触发 `onDeactivated()` / `onActivated()`。
- **防止双倍触发**：事件型 Provider（`DamageInfoProvider`、`CombatActionGuard`、`ExtraGameActionProvider`）在派发时由注册表做 O(1) 门控——只有当前 `active` Provider 派发的事件会进入宿主，standby 状态的低优先级实现自动短路。
- **自动回退**：若高优先级实现被反注册（例如服务端关闭或模块卸载），注册表自动将次高优先级实现提升为 `active`。

### 外部 Mod 的推荐接入模式（零强依赖 + 延迟重试）

参考 `neoforge/src/main/java/org/cubedstrike/neoforge/CubedStrikeNeoForgeMod.java`：

1. **Mod 主类不要直接 `import org.cubedstrike.api.*`**，防止未安装 CubedStrike 时触发 `NoClassDefFoundError`。
2. 在 `@Mod` 构造期、`FMLCommonSetupEvent`、`ServerAboutToStartEvent` 三个阶段执行幂等反射探测：
   ```java
   Class.forName("org.cubedstrike.api.PlatformSpecializedRegistry", false, classLoader);
   ```
   （若当前类加载器未找到，可回退探测 `Thread.currentThread().getContextClassLoader()`。）
3. 探测通过后，再通过反射加载独立的隔离桥接类（如 `CubedStrikeApiBridge`），在隔离类内部直接编写强类型注册代码；在 `ServerStoppedEvent` 时执行反注册清理。

---

## 3. 五组核心扩展点一览

| 扩展点 | 所在包 | Base 默认实现（2000） | NeoForge 实现（1000） | 典型 GameContent 用途（500） |
| --- | --- | --- | --- | --- |
| `DamageInfoProvider` | `org.cubedstrike.api.damage` | `SpongeDamageInfoProvider`（监听 Sponge 伤害/死亡） | `NeoForgeDamageInfoProvider`（`LivingIncomingDamageEvent` / `LivingDeathEvent`） | 接入 TaCZ `EntityHurtByGunEvent` / `EntityKillByGunEvent`，填充 `HitZone.HEAD`、`zoneMultiplier`、`weaponId`、`multipliers`、`tags` |
| `ItemCreationProvider` | `org.cubedstrike.api.item` | `SpongeItemCreationProvider`（副手槽位 + `/item replace`） | `NeoForgeItemCreationProvider`（原版 `ItemParser` 内存直解析，不碰副手） | 自定义枪械/配件组件构造 |
| `ArenaCleanupProvider` | `org.cubedstrike.api.world` | `SpongeArenaCleanupProvider`（清原版掉落物与箭矢） | `NeoForgeArenaCleanupProvider`（清 `ItemEntity`、全部 `Projectile` 子类与 `AreaEffectCloud`） | 清理特定 Mod 自定义非 `Projectile` 残留实体 |
| `CombatActionGuard` | `org.cubedstrike.api.combat` | `SpongeCombatActionGuard`（拦截右键使用与近战交互） | `NeoForgeCombatActionGuard`（拦截 `RightClickItem` / `AttackEntityEvent`，暴露 `shouldCancel`） | 在准备/大厅阶段拦截 TaCZ `GunShootEvent` / `GunReloadEvent`、LRTactical 投掷事件 |
| `ExtraGameActionProvider` | `org.cubedstrike.api.action` | `NoOpExtraGameActionProvider`（空实现） | `NeoForgeExtraGameActionProvider`（提供 `emit(event)` 骨架） | 推送烟雾部署/消散、闪光致盲、燃烧弹、开火、换弹、穿墙等 FPS 战术事件 |

---

## 4. 接入示例

### 示例 A：内容 Mod 注册高优先级 `DamageInfoProvider`（`IMPL_PRIORITY_GAMECONTENT`）

```java
public final class TaczDamageInfoProvider implements DamageInfoProvider {
    @Override
    public String id() {
        return "tacz";
    }

    // 在枪械命中事件中构造 DamageInfo 并同步派发：
    public boolean onGunHit(UUID victimId, UUID attackerId, boolean headshot,
                            double headshotMultiplier, double baseDamage,
                            double finalDamage, String gunId) {
        DamageInfo info = DamageInfo.builder(id(), victimId)
                .attackerId(attackerId)
                .hitZone(headshot ? HitZone.HEAD : HitZone.BODY)
                .zoneMultiplier(headshot ? headshotMultiplier : 1.0d)
                .baseDamage(baseDamage)
                .finalDamage(finalDamage)
                .weaponId(gunId)
                .multiplier("headshot", headshot ? headshotMultiplier : 1.0d)
                .build();
        return PlatformSpecializedRegistry.dispatchDamage(this, info) == DamageResult.CANCEL;
    }
}

// 注册：自动覆盖 NeoForge(1000) 与 Sponge(2000)
PlatformSpecializedRegistry.registerDamageInfoProvider(
        provider, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMECONTENT);
```

### 示例 B：推送烟雾弹事件以自动触发“烟雾中击杀”播报

主插件会自动监听 `ExtraGameActionProvider` 推送的事件，按竞技场维护 `RoundActionTracker`，并在每回合结束（`endRound`）、新回合开始（`beginRound`）及对局关闭（`closeArena`）时清空：

```java
ExtraGameActionEvent smoke = ExtraGameActionEvent.builder(
                provider.id(), ExtraGameActionType.SMOKE_DEPLOYED)
        .worldKey("multiworldplatform:de_dust2")
        .actorId(throwerUuid)
        .position(x, y, z)
        .radius(4.5)
        .durationMs(18_000L)
        .itemOrWeaponId("lrtactical:smoke_grenade")
        .build();

PlatformSpecializedRegistry.dispatchExtraGameAction(provider, smoke);
```

当 `config.toml` 中 `[chat] death_messages = "enhanced"` 时，击杀结算会自动检测攻击者/受害者是否位于活跃烟雾范围内并补上 `attacker_in_smoke` / `victim_in_smoke` 标签。

---

## 5. 死亡消息与回合诊断扩展

`org.cubedstrike.chat` 使用统一的 `WeightedMessageSelector`（`applicable + priority + dramatic`）：

1. 先调用每条规则的 `applicable(context)` 过滤出适用条目；
2. 对适用条目计算 `score = priority + random[0, dramatic]`；
3. 死亡消息（`DeathMessageFormatter`）取最高分 1 条作为主干，再附加 `[HEADSHOT]` 与 10 秒连杀 `[COMBO N]` 徽章；
4. 回合结算（`RoundDiagnosticEngine`）在 `endRound` 时按 `chat.round_diagnostic.max_entries` 取前 N 条广播给本场玩家与旁观者。

新增模板时直接向 `DeathMessageFormatter.registerEntry(...)` 或 `RoundDiagnosticEngine.registerRule(...)` 注册条目即可。

---

## 6. 开发与构建环境

仓库提供 `flake.nix`（JDK 21 devShell）：

```bash
# 进入 JDK 21 开发环境
nix develop path:. --override-input nixpkgs nixpkgs --no-write-lock-file

# 构建并测试全部子项目（:api、根 Sponge 插件、:neoforge）
bash ./gradlew :api:test :api:jar :test :jar :neoforge:jar --no-daemon --console=plain
```
