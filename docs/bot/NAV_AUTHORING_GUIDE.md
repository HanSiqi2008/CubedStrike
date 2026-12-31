# CubedStrike NavMesh 打标与精修指南

本指南面向地图作者与服务器管理员，说明如何将一张新建或导入的 CS 地图从自动烘焙（Bake）精修为可供各难度 Bot（`SIMPLE` ~ `GOD`）打出高质量攻防与道具配合的导航网格（`<arena>.nav.json`）。

---

## 1. 权限与准备工作

执行 `/csbot nav ...` 系列命令与使用编辑工具需要以下条件之一：
- 已安装外部权限插件（如 LuckPerms）：拥有 **`csbot.management`** 权限节点；
- 未安装外部权限插件：原版 **OP 等级 ≥ 3**。

> 仅添加/踢出/调难度 Bot 只需 `csbot.bot_manage` 权限节点。

### 推荐起手命令

```text
/csbot nav tool                  # 一次领取金剑、金斧、重锤，需要三个空位
/csbot nav tool inspect            # 单独领取 InspectTool 重锤
/csbot nav show maxdepth 2       # 自动开启 nav show，并显示当前 Area 及其 2 跳邻居
/csbot nav show glowdepth 1      # 可选：仅让当前及 1 跳邻居发光，远处的线框和角标不穿墙遮挡视线
/csbot nav show connections on   # 开关连接标签与粒子连线（默认开启）
```

### 视图元素说明
- **Focused Area（脚下/视线最近的 Area，绿色）**：
  - 中心 `billboard=center` 详情牌显示 `#ID [地名]`、坐标范围与尺寸 `(长x宽)`、`flags`、连接数。
  - 直接出发的连接标签平躺朝上并开启 `see_through`，箭头表示单向（`→`）或双向（`↔`），颜色区分连接类型：
    - 绿色 `WALK` / 金色 `JUMP` / 青色 `DROP` / 紫色 `CROUCH` / 白色 `LADDER`。
- **Adjacent Area（连锁显示的邻居，按深度青/黄/金/紫）**：
  - 中心 `billboard=vertical` 矮标签显示 `#ID [地名] (d深度)` 与 `长x宽`（始终不透墙）。
- **角标（属于 Wireframe，随该 Area 发光状态同步透墙）**：
  - **东南角（SE）**：编号 `#123`（按 Area 尺寸自动缩放）。
  - **西北角（NW）**：该 Area 拥有的 `flags` 列表（无 flag 不显示）。

---

## 2. 编辑工具速查

| 工具 | 物品 | 左键（Break） | 右键（Use） | Shift + 右键 |
| --- | --- | --- | --- | --- |
| **SelectTool** | 金剑（`/csbot nav tool select`） | 清空选区 | 选中 / 取消选中朝向的 Area | 切换单选 / 多选模式 |
| **InspectTool** | 重锤（`/csbot nav tool inspect`） | 选点 / 传送巡点 | 命中区域打印详情，空处继续巡点 | 同右键 |
| **SplitTool** | 金斧（`/csbot nav tool split`） | 沿红色预览线做**轴向拆分** | 第 1 次定顶点 1，第 2 次在**同一 Area** 内框选**区域拆分** | 清空已选顶点 1 |

主手持 InspectTool时，准星在 32 格内命中的最近导航面会显示临时边框，不改变实际选区，无需开启 `nav show`。同一区域只画一个框，优先级为聚焦、选中、查询。西北角显示标签列表，东南角显示区域编号，东北角单独显示战术点总数（如 `3x`），计入手动点和自动点。

上排显示区域、标签和出入连接，下排横向展示每个战术点的详情。右键命中导航面时打印详情，区域和各点之间用分隔线隔开。未命中时传送至已选点，并在同一区域循环选择下一点。射线按导航面计算，可能穿过没有导航面的墙体。

首次左键选中第一个点。之后每次先传送至上次选中的点，按保存的朝向转身并打印点位信息，再根据点击前的准星选择下一点。同一区域循环，换区从第一个点开始。未命中导航面时继续当前区域，切换物品可清除选择。位置方块和朝向条仅对自己显示，交替变色 100 tick，连续传送会更新位置并重新计时。

手持金斧时，准星指向的区域会显示红色轴向切分线，选定顶点后显示亮青色矩形预览。

---

## 3. 标准制作流程

### 已精修地图优先使用战术分析

在竞技场世界已加载且没有对局时，先预览，再决定是否保存。

```text
/csbot nav analyze de_dust2 preview
/csbot nav analyze de_dust2
```

预览只显示数量和耗时。保存会备份旧文件，保留当前内存中的区域、连接、手工标签和手动点位，重算自动战术点。编辑器中尚未保存的修改也会一并写入。旧标签 `SMOKE_POINT` 可作为 `SMOKE_SPOT` 使用。

完整 `bake` 会重建区域和连接，只按位置尝试迁移手工标签、地名和手动点位。旧区域拆分、合并或高度改变时可能丢失标注，手工连接需要重新核对。命令报告的不可达区域数按双方出生点沿有向连接统计，包含可能需要手工补边的平台。

### 第一步：初始烘焙（Bake）
进入目标竞技场维度后执行：
```text
/csbot nav bake
```
- 会自动备份旧的 `.nav.json` 到 `nav/backups/`；
- 从所有 CT/T 出生点与 C4 下包区向外洪泛采样，自动识别台阶、楼梯、浅水、1 格窄边（如铁栅栏）、可手开门/栅栏门、带顶盖/中途平台的梯子，并自动标注 `CT_SPAWN`、`T_SPAWN`、`BOMB_SITE`、`STAIR`、`DOOR`、`CROUCH`。

### 第二步：补齐跑酷/孤岛区域（FloodFill）
某些只能通过跳跃/连跳到达的阳台、箱顶、跳台无法从出生点自然走到，需要手动补采：
1. 自己飞/跳到该孤岛平台上；
2. 执行 `/csbot nav floodfill`（默认最多 1500 格，可传 `16..10000`）；
3. 系统会自动停在已有 NavArea 边界处并桥接同层 `WALK` / 跌落 `DROP` / 小跳 `JUMP`；
4. 用金剑多选跳台起点和落点，执行 `/csbot nav conn add JUMP`（单向或加 `both` 双向）建立跑酷跳边——Bot 执行器会自动助跑并在边缘起跳！

> 若某处 `floodfill` 失败，提示信息会直接告诉你具体原因（如被哪个现有 `#Area` 覆盖、或脚下/脚部/头部具体是什么方块挡住了净空）。

### 第三步：切分大 Area（为精准打标做准备）
自动优化会把大片平坦地面合并成大矩形（如 `12x16`）。**切忌把战术 Flag 直接打在超大 Area 上！**
- 原因：Bot 站位和投掷物落点都会取 Area（或相邻同 Flag 簇）的中心区域。如果把 `RAT_SPOT` 或 `SMOKE_SPOT` 打在一块 `10x10` 的大地板上，Bot 会傻站在空地正中间而不是缩在角落。
- 做法：用**金斧（SplitTool）**右键框选角落 `1x1` 或 `2x2` 的小格拆出来，或者左键按轴切开，再单独给小 Area 打标。

### 第四步：战术打标与连接精修
使用金剑选中目标 Area（支持多选批量打标）：
```text
/csbot nav area flag add <FLAG>
/csbot nav area flag remove <FLAG>
/csbot nav area place <地名>
```

### 第五步：保存与重载
所有编辑都在内存中生效，**务必保存**：
```text
/csbot nav save      # 写入 <arena>.nav.json
/csbot nav reload    # 清空内存缓存，下次访问时从磁盘重新加载（会丢弃未保存修改）
```

---

## 4. 全部标准 Flag 详解与打标原则

下面列出代码中实际生效的 17 个标准 Flag，按用途分类说明。

### A. 蹲点、架枪与防守点位（最影响实战强度的 4 个标签）

| Flag | AI 实际行为 | 推荐尺寸与位置 | 常见误区 |
| --- | --- | --- | --- |
| **`HOLD_A`** | 被分配防守 A 点的 CT Bot（以及下包后守包的 T）会优先占领此点架枪 | `1x1` ~ `2x2`，放在 A 点掩体后、包点斜角、回防优势位 | 不要把整个 A 点地板全标 `HOLD_A`，应挑 3~6 个有掩体/交叉火力的具体站位 |
| **`HOLD_B`** | 同上，对应 B 点防守站位 | `1x1` ~ `2x2`，B 点 3~6 个优质防守位 | 同上；确保每点至少有 2~3 个可分散站位，避免 CT 扎堆 |
| **`SNIPER_SPOT`** | 狙击手人格（`SNIPER`）与开局抢点 Bot 会优先争抢；高难度 Bot 清点时会**主动预瞄**此位 | `1x1` ~ `2x2`，中路对狙位、A 大/B 通长直线视野优势位 | 不要标在没有退路或视野被墙挡住的地方 |
| **`RAT_SPOT`** | 阴人位：到达后**自动潜行静蹲**，即使听到附近脚步也会按难度克制不乱蹦出来；高难度 Bot 会主动预瞄清点 | 严格建议 **`1x1` ~ `1x2`**，贴墙死角、门后、箱后 off-angle | **切忌标太大**，否则 Bot 会蹲在过道正中间变成活靶子 |
| **`POST_PLANT`** | 守包优势位：T 下包后优先抢占距 C4 `<= 28` 格的此点架包；高难度 CT 回防时也会主动预瞄此位 | `1x1` ~ `2x2`，包点直架位、A 坑/香蕉道/掩体后守包角 | 建议每个包点标 2~4 个不同角度的守包位，防止 T 扎堆 |
| **`RETAKE_ENTRY`** | CT 回防集结点：C4 已下、存活 CT ≥ 2 且时间充裕（≥18s）时，CT 会先在距 C4 `8..28` 格的此点短暂等待队友（最多 4 秒）再同步进点，避免葫芦娃送头 | `2x2` ~ `3x3`，包点外入口掩体后、回防连接口 | 不要标在离包点太近（`<8` 格会被包点 T 直接架死）或太远（`>28` 格）的地方 |

### B. 区域控制与关键卡口

| Flag | AI 实际行为 | 推荐尺寸与位置 | 常见误区 |
| --- | --- | --- | --- |
| **`MID_CONTROL`** | 自由人/中路型 Bot 会在开局与中期围绕此区域争夺中路控制权、防止侧翼包抄 | `2x2` ~ `4x4`，中路枢纽、拱门、连接口 | 地图若无明显中路，可标在连接 A/B 的关键中转区 |
| **`CHOKE_POINT`** | 交火咽喉：Bot 移动和架枪时会把准星**重点预瞄**向视野内最近的 `CHOKE_POINT` | `2x2` ~ `3x3`，A/B 入口门洞、香蕉道拐角、中门 | **宁精勿滥**！全图 4~8 个真正的必经咽喉即可；标太多会稀释预瞄焦点 |
| **`AVOID`** | 寻路与选点时尽量绕开（高惩罚权重），不作为站位或撤退目标 | 危险死胡同、容易卡住的装饰台、暴露无掩体的高台边缘 | 不要误标在唯一必经之路上 |

### C. 投掷物战术点位（按“落点语义”标注）

> 重要机制：相邻且拥有相同投掷物 Flag 的多个 Area 会自动聚合成一个 **FlagCluster**，且同一队伍对同一个点位有 **20 秒共享冷却**，避免 5 个 Bot 往同一个地方狂丢 5 颗烟/闪。

| Flag | AI 实际行为 | 怎么标才准 | 常见误区 |
| --- | --- | --- | --- |
| **`SMOKE_SPOT`** | **掩护自己**：当该点位位于 Bot 即将行进的路径或掩护路线上且处于交火/抢点期，Bot 会朝此处封烟遮挡敌方视野 | `2x2` ~ `3x3`，标在**烟雾应该落下的过点/门洞/狙位前**（例如中门、CT 警家过点、警中） | 不要标在自家出生点里；应标在需要隔断敌方枪线的路口 |
| **`FLASH_SPOT`** | **路径意图提示（Hint）**：含义是“如果 Bot 接下来打算去这个方向，就提前丢一颗瞬爆闪”——且内置防白自己/队友检测 | `2x2` ~ `3x3`，标在**拐角出口后方/包点入口上方可见空地**（Bot 推进前能从掩体后解算出抛物线或反弹弹道的位置） | 不要标在完全封闭的小黑屋死角里（弹道解算器打不进去就不会丢） |
| **`HE_SPOT`** | **进攻清点雷**：当该点附近有敌情/交火信号时，Bot 会朝此处丢手雷（高难度会掐雷） | `1x2` ~ `3x3`，标在敌人高频聚集的掩体后、香蕉道木桶、包点死角 | 适合标在常见架枪位/狭小拐角，不要标在空旷大街中间 |
| **`MOLOTOV_SPOT`** | **进攻清点火**：逻辑同 `HE_SPOT`，且会自动跳过已经在燃烧的区域，防止重复烧火 | `1x2` ~ `3x3`，标在常规防 Rush 咽喉、下包位、常见阴人位 | 与 `RAT_SPOT` / `HOLD_A` / `HOLD_B` 重叠标注效果极佳（攻方会自动用火清这些点） |

### D. 系统自动标注的地形/目标 Flag（一般无需手动改，补漏时按需添加）

| Flag | 含义 | 说明 |
| --- | --- | --- |
| **`BOMB_SITE`** | C4 下包区域 | `bake` 自动根据竞技场 `c4Plants` 配置标注；若手动 `create`/`floodfill` 了包点内区域可手动补上 |
| **`CT_SPAWN`** | CT 出生点 | `bake` 自动标注 |
| **`T_SPAWN`** | T 出生点 | `bake` 自动标注 |
| **`CROUCH`** | 需蹲下通行（净空 1.5 ~ 1.8 格） | `bake` 自动标注；Bot 进入时强制按住潜行 |
| **`STAIR`** | 楼梯表面 | `bake` 自动标注；用于平滑爬梯与高度差判定 |
| **`DOOR`** | 含可手开门/栅栏门 | `bake` 自动标注 |

---

## 5. 常用命令完整参考

```text
# 视图与调试
/csbot nav show [on|off]
/csbot nav show maxdepth <0..7>          # 递归显示层数（未开 show 会自动开启）
/csbot nav show glowdepth <0..999>       # 线框与角标发光最大深度（默认 999）
/csbot nav show connections [on|off]     # 开关连接标签与粒子连线
/csbot nav debug [on|off]                # 实时查看 Bot 寻路折线、状态与投掷物弹道预测
/csbot nav memory [on|off|ct|t]          # 查看队伍视野记忆（绿=刚清/黄=过时/红=未清）、报点与听觉

# 选择与区域 CRUD
/csbot nav select mode <single|multi>
/csbot nav select clear
/csbot nav select add [id]
/csbot nav select remove [id]

/csbot nav area info [id]
/csbot nav area pos1 / pos2 / create     # 手动两点创建新 Area
/csbot nav area split cell [size]        # 从脚下拆出 size×size 小格
/csbot nav area split x <coord>          # 沿 X 轴拆分
/csbot nav area split z <coord>          # 沿 Z 轴拆分
/csbot nav area resize <minX> <minZ> <maxX> <maxZ> [y]
/csbot nav area delete [id]
/csbot nav area place <name>
/csbot nav area flag add <FLAG>
/csbot nav area flag remove <FLAG>

# 连接 CRUD（需先用多选选中 [1] 起点和 [2] 终点，或显式传 fromId toId；默认 oneway）
/csbot nav conn list [areaId]
/csbot nav conn add <WALK|JUMP|DROP|CROUCH|LADDER> [oneway|twoway]
/csbot nav conn remove [both]

# 烘焙、局部特化烘焙、优化与持久化
/csbot nav bake [arena]
/csbot nav analyze [arena]
/csbot nav analyze <arena> preview
/csbot nav floodfill [maxCells]
/csbot nav localbake HIGH_DROP [radius]  # 局部补充 0.55..16 格高空单向 DROP
/csbot nav optimize                      # 合并相邻同属性小矩形
/csbot nav save [arena]
/csbot nav reload
```

---

## 6. 一张图打标完成后的验收清单

1. **连通性检查**：开 `/csbot nav show maxdepth 4`，走遍 CT/T 出生点 → A 点 / B 点 / 中路，确认没有断连或只通单向（除非是有意的单向跳下 `DROP`）。
2. **A/B 点位平衡**：A、B 两点各至少有 3~5 个 `HOLD_A` / `HOLD_B`，搭配 1~2 个 `SNIPER_SPOT` 和 2~4 个 `RAT_SPOT`（且均为 `1x1` ~ `2x2` 小 Area）。
3. **关键交火与道具点**：全图 4~8 个 `CHOKE_POINT`；关键过点有 `SMOKE_SPOT`，关键进攻拐角有 `FLASH_SPOT`，常见死角有 `HE_SPOT` / `MOLOTOV_SPOT`。
4. **实战跑一局 5v5 观察**：
   - 开 `/csbot nav debug on` 观察：Bot 是否会卡在某处、跑酷 `JUMP` 是否跳得上去、投掷物橙色预测线是否能顺利落到你标的 `*_SPOT`。
   - 开 `/csbot nav memory ct` / `t` 观察：Bot 推进时是否会合理清点、听到声音后是否会正常响应。
5. **最后务必执行 `/csbot nav save`**！
