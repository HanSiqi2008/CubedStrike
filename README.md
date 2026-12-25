# 警匪大战：海绵 (CubedStrike)

注：该插件项目和`docs/`目录部分文档为AI生成

（注意到该插件中文名及英文名不一样）

## 介绍

这是一个面向 Sponge 12 平台的小游戏插件，其还原了 Hypixel 服务器中《警匪大战》游戏，及其灵感来源《反恐精英》的大部分游戏机制。尽管其很多设计与 [SpigotMC](https://spigotmc.org) 中的插件 [Cops and Crims](https://www.spigotmc.org/resources/cops-and-crims-minigame-now-supporting-templates.16641/) 类似，我仍需强调这是一个完全独立的插件。

和《反恐精英》一样，阵营被分为"反恐精英"和"恐怖分子"，恐怖分子的任务是安置炸弹并使其引爆，反恐精英的任务是肃清恐怖分子，并阻止炸弹爆炸。单局游戏支持最多 5 vs 5 的对决。

该插件中文名《警匪大战：海绵》是沿用 Hypixel 的中文译名加上插件运行平台，英文名则是将 Cubed(立方) 和 Strike 拼接而成。内部名称缩写为 CSS 或者 CS:S，与我们原测试人员很喜欢玩的游戏《反恐精英：起源》的缩写是同一个哦awa

该插件完全不自带任何武器相关的机制或者实现，仅仅提供游戏框架。测试期间我们使用了 [TACZ模组](https://modrinth.com/mod/timeless-and-classics-zero) 提供游戏内武器。

## 运行平台及其依赖

- Java 21
- Minecraft 1.21.1
- [SpongeVanilla 12.0.3](https://dl.spongepowered.org/spongevanilla?minecraft=1.21.1) / [SpongeNeo 12.0.3+](https://dl.spongepowered.org/spongeneo?minecraft=1.21.1)
- [MultiWorldPlatform 1.0.0](https://github.com/WiiRTwilight/MultiWorldPlatform)

## 安装插件并运行

准备好一个 NeoForge 1.21.1 服务端，将 SpongeNeo, MultiWorldPlatform, CubedStrike 插件全部扔进`mods/`文件夹即可。

## 指令及权限

```
/cs setuparena <arena_name>    cs.setuparena
/cs enablearena <arena_name>    cs.enablearena
/cs disablearena <arena_name>    cs.disablearena
/cs rmarena <arena_name>    cs.rmarena
/cs forcestart    cs.forcestart

/cs reload # 更安全的重载    cs.reload
/cs reload <all/main/shop/arena> # 不那么安全的重载    cs.reload

/cs gui    cs.gui
/cs join <arena_name>    cs.join
/cs spectate <arena_name>    cs.spectate
/cs leave    cs.leave
/shout    cs.shout

# 以下权限都归cs.setuparena管
/cs setwaitinglobby    
/cs tspawn    
/cs ctspawn    
/cs c4pos    
/cs save    
```

## 配置文件

位于`config/cs-sponge/`文件夹内。

<details><summary>配置文件内容</summary>

### 主配置文件

```toml
[game]

# 服务器中显示的服务器地址
server-address = "example.com"

# 商店物品
shop-item = "minecraft:clock"

# 定义阵营出生点外多远范围为购买区域（单位：格，作半径）
shopping-range = 2

# 队友伤害（默认：true）
friendly-fire = true

# C4爆炸范围（单位：格）
c4-explode-range = 16

# C4 爆炸伤害衰减最大波及范围（格，在此范围外完全无伤）
c4-damage-falloff-range = 32

# 在指定爆破地点坐标附近安放C4的范围，这里指半径（单位：格）
c4-plant-range = 2

[time]

# 当人数足够，在等待大厅等待游戏开始的时间
lobby-waiting-time = 30

# 准备阶段时间（单位：秒）
# 在此时间内，玩家不能移动，不能攻击，不能开火，允许丢弃物品，允许打开商店
prepare-time = 10

# 商店开放时间（单位：秒）
shopping-time = 60

# 回合时间（单位：秒）
# 注：原版时间为115秒
round-time = 180

# 炸弹时间（单位：秒）
c4-time = 40

# 回合结算缓冲时间（单位：秒）
# 在当前游戏回合结束之后，进入下一回合准备阶段所需要花费的时间
check-time = 5

# 结束缓冲时间（单位：秒）
# 当有一个队伍率先打出8胜取得最终胜利的时候，从清除所有玩家物品宣布该阵营的最终胜利到所有玩家返回主世界出生点所需等待的时间
end-waiting-time = 10

[eco]

# 初始资金
start-money = 800

# 个人资金上限
# 达到这个数字之后个人无法再获得经济点
max-money = 16000

# 击杀奖励
# 由于我懒所以这里采用1.6统一的300大洋奖励，不会按照武器类型分类奖励
kill-reward = 300

# 歼灭敌方/时间耗尽获胜奖励
win-reward-default = 3250

# T方引爆/CT方拆除 C4 获胜奖励
win-reward-c4 = 3500

# 安放/拆除C4的个人奖励
plant-defuse-bonus = 300

# 连败经济补偿梯度
lose-streak-bonuses = [1400, 1900, 2400, 2900, 3400]

# T方超时未下包且存活时，是否剥夺T方阵营中该回合幸存者的本回合战败补偿（保枪惩罚）
t-timeout-survive-no-money = true

[spectator]

# 是否启用竞技场旁观功能（/cs spectate <arena_name>，/cs leave 退出旁观）
enable = true

# 是否在 /cs gui 箱子菜单中为已开始的竞技场显示旁观入口
gui_enable = true

[chat]

# 死亡消息模式：basic（基础）或 enhanced（包含爆炸/烟雾/[HEADSHOT]/[COMBO N] 等详细信息）
death_messages = "basic"

[chat.round_diagnostic]

# 是否在每回合结束后播报回合诊断/高光结算
enable = true

# 每回合最多播报的诊断条目数
max_entries = 2

# 以下内容用于定义所有T方玩家进入新的竞技场开始游戏，或者阵亡玩家重生进入下一回合时（不包括存活的玩家，存活玩家应保留上回合物品）获得的基本武器装备
[[t-kit]]
got-item = "tacz:modern_kinetic_gun"
component = '[minecraft:custom_data={GunId:"mcs2:cs_glock",GunFireMode:"SEMI",GunCurrentAmmoCount:20,HasBulletInBarrel:1b}]'
count = 1

# 物品类型，直接决定槽位，有 main, sub, knife, throwable, special（仅C4和拆弹器可定义为special）, main-ammo, sub-ammo, helmet, chestplate, leggings, boots, sub-hand, shop
# 在初始阶段发物品，物品类型定义是不推荐重复的
inventory-type = "sub"

[[t-kit]]
got-item = "tacz:ammo"
component = '[minecraft:custom_data={AmmoId:"tacz:9mm"}]'
count = 60
inventory-type = "sub-ammo"

[[t-kit]]
got-item = "lrtactical:melee"
component = '[minecraft:custom_data={MeleeWeaponId:"lrtactical:dagger"}]'
count = 1
inventory-type = "knife"

# 以下内容用于定义所有CT方玩家进入新的竞技场开始游戏，或者阵亡玩家重生进入下一回合时（不包括存活的玩家）获得的基本武器装备
[[ct-kit]]
got-item = "tacz:modern_kinetic_gun"
component = '[minecraft:custom_data={GunId:"mcs2:cs_usp",GunFireMode:"SEMI",GunCurrentAmmoCount:12,HasBulletInBarrel:1b,AttachmentMUZZLE:{id:"tacz:attachment",count:1,components:{"minecraft:custom_data":{AttachmentId:"mcs2:usp_silencer"}}}}]'
count = 1
inventory-type = "sub"

[[ct-kit]]
got-item = "tacz:ammo"
component = '[minecraft:custom_data={AmmoId:"tacz:45acp"}]'
count = 60
inventory-type = "sub-ammo"

[[ct-kit]]
got-item = "lrtactical:melee"
component = '[minecraft:custom_data={MeleeWeaponId:"lrtactical:dagger"}]'
count = 1
inventory-type = "knife"

# CT阵营特有的初始拆弹器作为初始工具
# 由于我计划把黑曜石定义为需要被拆除的C4方块，因此初始是钻石镐，拆除c4需9.4秒
[[ct-kit]]
got-item = "minecraft:diamond_pickaxe"
component = '[minecraft:can_break={blocks:["minecraft:obsidian"]}]'
count = 1
inventory-type = "special"
```

### 商品单元文件（用于定义单个商品）

位于`config/cs-sponge/shop/xxx.toml`

``` toml
[info]

# 商品名称
name = "M4A1"

# 商品介绍
lore = "花费：$3100"

# 商品花费的经济点
cost = 3100

# 商品所在的箱子菜单槽位
menu-slot = 5

# 在商店里显示的物品
display-item = "tacz:modern_kinetic_gun"

# 在商店里显示的物品的NBT数据
display-component = '[minecraft:custom_data={GunId:"mcs2:cs_m4a1s",GunFireMode:"AUTO"}]'

[[item]]

# 获得物品 tacz:modern_kinetic_gun
got-item = "tacz:modern_kinetic_gun"

# 获得物品数量
count = 1

# 物品 nbt 中 component 的内容
# 以下示例会使得玩家最终获得的物品等价于通过指令`give @s tacz:modern_kinetic_gun[minecraft:custom_data={GunId:"mcs2:cs_m4a1s",GunFireMode:"AUTO",GunCurrentAmmoCount:20,HasBulletInBarrel:1b,AttachmentMUZZLE:{id:"tacz:attachment",count:1,components:{"minecraft:custom_data":{AttachmentId:"mcs2:m4a1s_silencer"}}}}] 1`获得的物品
# 可不写，不写就为空
# 如果不使用单引号，可能会被解析器当成数组处理然后报错
component = '[minecraft:custom_data={GunId:"mcs2:cs_m4a1s",GunFireMode:"AUTO",GunCurrentAmmoCount:20,HasBulletInBarrel:1b,AttachmentMUZZLE:{id:"tacz:attachment",count:1,components:{"minecraft:custom_data":{AttachmentId:"mcs2:m4a1s_silencer"}}}}]'

# 购买后以什么类型的武器放置在玩家背包对应的位置
inventory-type = "main"

# 当该物品所需要的放置的背包内位置被占用满了，是否将原来玩家背包有的物品丢弃到地面上，并替换为玩家购买的物品
# 如果为 false，则聊天栏提示玩家需要先手动扔掉该物品再购买
inventory-replace = false

[[item]]
got-item = "tacz:ammo"
count = 60
component = '[minecraft:custom_data={AmmoId:"tacz:556x45"}]'
inventory-type = "main-ammo"
inventory-replace = true
```

### 竞技场单元文件（定义单个竞技场）

位于`config/cs-sponge/arena/xxx.toml`

``` toml
[map]

# 在计分板上显示的名称
display-name = "Unexist!"

# 位于哪个世界/维度
# 多世界由 MultiWorldPlatform 插件管理
# 理论上，多世界插件的命名空间是"multiworldplatform",定义的维度名叫"unexist",这里就应该写作"multiworldplatform:unexist"
dimension = "multiworldplatform:unexist"

# 是否启用该竞技场
enabled = false

[rule]

# 开始游戏所需最少玩家数
min-player = 2

# 竞技场允许的最大玩家数
max-player = 10

# 获胜所需回合数
win-rounds = 8

# 是否启用半场自动换边并重置经济与装备（例如在打满 win-rounds - 1 局时触发，包括初始资金和初始套件的重新发放，连败数也归0）
halftime-switch = false

# 平局时是否开启加时赛
# 加时赛经济重置为 overtime-start-money 中定义的数字
overtime-enable = false

# 加时赛第一回合初始资金
overtime-start-money = 10000

# 加时赛胜局判定的胜场回合数
overtime-win-rounds = 4

# 是否关闭该竞技场的自然回血（默认false）
# 对应MC游戏规则 naturalRegeneration
natural-regeneration = false

# 是否允许玩家饱食度自然消耗（默认false）
natural-hungry = false

# 是否关闭昼夜更替
# 对应mc游戏规则 doDaylightCycle
doDaylightCycle = false

# 游戏进行时，竞技场处于什么时间（决定竞技场天色是白天还是晚上）
# 按照mc刻计算，例如6000代表正午
mc-time = 6000

[place]

# 该竞技场的等待大厅位置
lobby-location = [127,0,255]

# CT阵营出生点
# 定义五个坐标用于最多五个人的出生点
# 以下坐标纯属假设
ct-spawn = [
  [0,0,0],
  [1,1,1],
  [2,2,2],
  [3,3,3],
  [4,4,4]
]

# T阵营出生点
# 哦对了顺带一提浮点数是允许的
t-spawn = [
  [6,6,6],
  [7,7,7],
  [8.0,8.0,8.0],
  [9.5,0.0,8.5],
  [5,5,5]
]

# C4安放点
# 定义两个坐标用于A，B两个C4安放点
c4-plant-location = [
  [1023.25565,0,32767.32],
  [1024.12788,0,32.32767]
]
```

</details>

## 平台特化与扩展接入

本项目采用多子项目结构（`:api` + 根 Sponge 插件 + `:neoforge`），支持通过 `PlatformSpecializedRegistry` 按优先级接入 NeoForge 平台实现及 TaCZ/LRTactical 等内容模组。详细接入方式见 [docs/PLATFORM_INTEGRATION.md](docs/PLATFORM_INTEGRATION.md)。

## 许可协议

我们使用 GPLv3.0 协议。至少目前如此。

### 为什么使用 GPLv3.0 协议

受限于测试人手严重不足，有些很早之前就注意到的恶性漏洞，或者 BUG，我们没法提供准确的问题诊断，AI 的修复我们也无法确认是否有效。

我希望所有使用该项目搭建警匪大战小游戏服务器的管理者能够开源针对该插件的补丁（无论是使用 Mixin 的外部模组补丁，还是直接修改插件源码修复的），这使得我能要求 AI 更好的修复该警匪大战插件中存在的问题（这也是我为什么选择 GPLv3.0 的原因）。包括截至2026.12.18仍未得到验证的"幽灵玩家"（竞技场玩家归属问题，在人数足够多场景足够复杂的情况下，可能出现玩家对应的竞技场归属出现问题，这需要接近大型服务器的玩家基数才能得到验证）问题。

同时我们也欢迎社区提交的功能更新或者修复，确保该插件能继续发展下去。