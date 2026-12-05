# Decisions

Architecture Decision Records for the Compose shell. Format: decision →
context → consequences. Newest first. Numbering is per repository, so these
numbers have nothing to do with the desktop shell's or the core's.

## ADR-0039 · 删页先删后撤，不问要不要删

删页原来弹一个确认框：「『标题』及其全部子页面都会被删除，无法撤销。」——一个既拦着删除、又说撤不回来的框。
要的是另一套：先删掉，然后给一条能撤的浮条。框把删除挡在外面，浮条才是把东西放回去的那条路——两者问的是同一件事
（「你刚做了什么，怎么把它放回去」），而框问在了更差的位置。

**先删，再撤，不问。** 页面 ⋯ 菜单的「删除」按下即删：抽屉里的那一行（连同它的子页）当场不见，撤销浮条跟着起来，
写着「页面已删除」或者「页面及其 N 个子页面已删除」。窗口之内点撤销，页面原样回来；不点，那笔写才真的发出去。

**撤销不是「把删掉的放回去」，是「一笔从未发生的写」。** `quire-core` 没有恢复删页的能力——删页不进历史栈，
storage 里只记一条 `PageDeleted`。所以这里用的是 ADR-0015 那套乐观删除：树行先藏，真正的 `deletePage`
命令等窗口关上才发；撤销就是把这笔写丢掉，页面从来没被删过。

**最后一份文档留着。** 删空了就回不来了——没有回收站，也没有恢复——而桌面端也拒绝这一次删除
（「至少要保留一个页面」）。这条护栏在 ViewModel 里，不在 core 里。

后果：

- `PageTree.subtreeIds` 是纯模型：抽屉要藏的不只是那一行，还有它的整棵子树——否则树里留着一条父亲已经没了的子页
  （JVM 单测：`app/src/test/java/dev/quire/compose/ui/PageTreeTest.kt`）。
- 正在读的那一页会跟着走：删掉正在读的那一页，读的人不会继续读一份已经在走的文档。
- 抽屉跟着删除一起关：撤销浮条画在抽屉后面的页面上，抽屉挡着就等于没有撤销——看不见的浮条不是一个 offer。
- 撤销浮条仍然是那一条宿主、那一个 `token`（ADR-0033）：三种窗口——笔记、任务、页面——谁新谁占。

## ADR-0038 · 先关速记窗口，再弹「已发送」

➤ 的小票原本在按下的那一瞬间就升起来：写入、弹小票、清草稿、关窗口，四件事在同一次点击里做完，于是在下一帧里
小票和窗口一起消失——小票浮在一块正要走的遮罩上，还没退场的键盘压着它下半截。读的人看到的是「底下露出半块牌子」，
而不是「刚才那条笔记进列表了」。

**先关窗口，再弹小票。** 顺序是产品的：➤ 关掉速记窗口，窗口带走键盘，页面安静下来，小票才在这之后升起。所以小票
由窗口挂起（`StagedReceipt.stage`），由外壳在窗口关掉之后取走（`StagedReceipt.take`）——闸门在闸门自己身上，
不在调用点上，「窗口还开着时取不到」这条规则只有一处，两边不会跑偏。

**键盘也等。** 键盘的 inset 是键盘自己的实话：它归零，键盘才算走。等待是有界的（600ms），所以一台不肯走的键盘
只能让小票晚一点出现，不能把它吃掉。

后果：

- `StagedReceipt` 是纯模型，JVM 单测直接测它：窗口还开着时取不到、取过一次就不再有、第二次 ➤ 换掉上一张小票
  （`app/src/test/java/dev/quire/compose/ui/StagedReceiptTest.kt`）。
- 桌面端是同一个道理：小票落在主窗口上，从不画在正在关的那个弹窗里；弹窗自己另有一块小票，读够了才关。
  这一版把这个顺序补到手机这一侧。
- 撤销浮条不受影响：小票不是 snackbar，两者的宿主不同（ADR-0033）。

## ADR-0037 · 笔记详情页有一块盘子，时间写在脸上

详情页原来把正文直接铺在页面底色上、用的就是页面自己的墨色：读者要自己判断哪一句是那个人的话、哪一句是这个
app 的控件——「＋ 评论」和标签行看起来和正文是同一种东西。而「这条笔记什么时候写的」要先点 ⋯、再点详细信息
才看得到，一个问题被藏在两层后面。上一轮把详情页定成「只读」，正文能看不能改，编辑只剩列表上的入口。

**正文和标签在同一块盘子里。** 盘子是列表卡片那层半透明底（`card`）加一条解出来的边（`plateBorder`，
ADR-0036），圆角和卡片同一种；标签落在盘子底部，用一条分隔线和正文分开。评论卡、列表卡、编辑框和这块盘子
共用同一个边 token，所以页面上只有一种「凸起的东西」。

**修改时间、创建时间、字数、置顶状态写在页上。** 创建时间和修改时间相同的那一行不画——两行写同一个时刻，
读的人会找那两个时刻之间不存在的区别。

**相对时间（「24 分钟前」）不上页。** 两个理由，第二个是硬的：这台机子把系统字号调到 1.45，
「修改 2026-11-13 02:14 · 24 分钟前 47 字」量出来超出一行，尾部被切成「24 分…」——一个缺了尾的时间戳比
没有这个时间戳更坏。第一个理由是它已经在列表卡片上说过一次，而详情页是给「24 分钟前」不够精确的人来的。

**编辑是这块盘子的一个模式，不是另一个页面。** 阅读态与编辑态的几何一样（同圆角、同底色、同边、同内边距），
切换时页面不重排；顶栏换成 取消 / 完成；返回手势先退出编辑态再退出笔记，打了半句不会被一次返回吃掉。完成是
一次写入，所以它和别的写一样有一条撤销浮条。

**置顶回到 ⋯ 里，页面上不放置顶按钮。** 那条的文案随状态翻转（置顶 ↔ 取消置顶）。

后果：

- 这一轮推翻「笔记详情页改为只读」（CHANGELOG 里那一节保留，作为被推翻的那一步）。
- 笔记打开时顶栏换成 `NoteDetailBar`（← / 编辑 / ⋯）：列表的搜索、排序、标签行对一条打开着的笔记没有
  可作用的对象。
- 置顶与取消置顶会刷新 `edited`（原有行为，不是这轮加的），页上的时间因此会跟着动；实测置顶一次，
  「修改」从 02:14 走到 02:45。
- 标签列是自然宽度而不是固定宽度：12sp 的「修改」在这台机子上量到 34.dp，一个 32.dp 的列把它切成「修」。
  两个标签都是两个字，自然宽度自己就对得齐。

## ADR-0036 · 盘子的边是每个主题解出来的，不是一个挑好的常数

`cardBorder` 是一层叠加——白 12%（明亮是黑 8%）。实测它叠在盘子底色上、对着页面只有 1.35:1（明亮）到
1.72–1.84:1（其余十一套）。这是一条读不出来的线：用它画盘子，盘子上去以后页面只是脏了一块。「把正文和背景
分开」这件事靠这层边是分不开的。

**边是解出来的。** `plateBorder` 对每个主题取 `bg → fg` 混入比中最小的、同时对页面两端都 ≥2.2:1 的那一个，
二分求解到 1e-3。解不出来（连纯 `fg` 都不够）就退回 `fg`。

**门槛 2.2:1 是结构线的门槛，不是文字的门槛**，和桌面端用的是同一个数；正文墨色另有 ≥4.5:1 的断言。

**渐变主题的两个色标都要跑。** 这一轮表里四套渐变的下端都比上端暗，所以实际起约束的是上端——翡翠绿要 30.9%
（暗夜蓝只要 27.1%）是因为它的上端 `#0F4938` 本身比暗夜蓝的页面亮得多，线得跟着往上提，下端 `#0A2442` 反而
轻松到 3.33:1。对下端也跑一遍不是补已知的洞，是因为下一套主题的渐变方向没有规定。

后果：

- 12 套主题各有各的混入比（明亮 38.0%、翡翠绿 30.9%、荣艳红 27.8%、暗夜蓝 27.1%……），新增主题不用有人
  再记得挑一次。
- 列表卡片、评论卡片、正文盘子、编辑框用同一个 token，所以一处改，处处改。
- 门是 `PlateContrastTest`（4 条）：逐主题断言边 ≥2.2:1 对 `bg` 与 `grad2`、边 ≥1.5:1 对盘子自己的底色、
  盘子底色 ≥1.12:1 对页面、正文墨色 ≥4.5:1，并且有一条 control 专门证明旧的 `cardBorder` 仍然不够格。那条
  control 一旦变红，说明 `cardBorder` 被改成了真边——那时两个 token 其实是一个，得有人决定留哪个。

## ADR-0035 · 任务菜单里没有「移到【xx】」,只有一道「移动到」的门

任务的 ⋯ 菜单原来给每个清单一行：收集箱是「移到收集箱」，其余是「移到「工作」」「移到「读书」」。清单是用户自己建的，
数量的多寡因此决定了一个菜单的长度——十个清单就把「复制」和「删除任务」挤出面板，而这个菜单是关于**这个任务**的，
不是关于这个库有几条清单的。新建一个清单还要给别人的任务菜单加一行，这件事本身就是不对的。

现在菜单里只有一行「移动到…」，点开是第二层：一个面板，一行一个目的地，收集箱第一、其余按自己的次序，每个清单带着它
自己的颜色点。省略号是这 app 自己的记号——它标的是一道会再开一道门的门，和「指令…」同一种写法。

**第二层是单独开的面板，不是叠在上面的第二张面板。** 菜单先关，选择面板再起——这和「指令」那道门是同一步路（菜单
先关、对话框再起）。两张面板同时开着只会在一层暗色之上再叠一层暗色，而这一层的内容本来就只有这些选择；叠着开还
多出一个问题：关掉上面那张之后，下面那张该不该还在。

**任务现在所在的那一个清单不藏起来，而是打勾。** 原来的菜单是把它跳过的——「移到它已经在的清单」是一行什么也不做的
事。可是在一个挑选目的地的地方，「我已经在哪儿」和「我能去哪儿」是同一个列表里的两个问题；打勾的那一行同时回答了
这两个。点它什么也不会发生，而这一行存在的意义在任何人点它之前就已经说完了。

目的地列表是 `OrgModel.moveTargets` 投影的，`selected` 一律为假：这个挑选器选的不是**看哪个视图**，是**这个任务住
哪儿**，点亮哪一个是任务的事实，不是页面的事实。清单不在了的任务按收集箱读（和行本身同一条规则），所以勾落在和它
读起来一样的那一行上。

后果：菜单的长度不再随清单数增长；任务的移动仍然只写一次（`orgTaskList`），第二层只是把「选哪个」换了个地方问；
详情页的「清单」一行（chip）和看板的跨列拖拽不变——它们本来就是一次点击的事。

## ADR-0034 · 只有对端确认回推后才推进主动同步基线

主动同步先拉取、合并并应用本地结果，再将合并快照推回对端。此前本地应用完成时就写入
peer shadow；若对端拒绝或无法收到回推，下一轮会把这份尚未共同确认的状态当作共同基线，
进而把对端缺失的本地行误判为删除。

主动同步现在暂存合并快照，只在回推收到成功响应后提交为 shadow。失败时丢弃暂存值并保留
旧 shadow。接收方仍在成功处理入站快照后提交 shadow，因为它已把发送方的合并快照应用到
本地；发送方只有拿到成功响应才提交，因此响应未到达时发送方仍以旧基线合并，保留其本地
独有内容。

## ADR-0033 · 顶栏不给撤销,浮条给；一勾也有一条浮条

Three asks from a phone in the hand, and the fourth turned out to be already
delivered — which is worth recording, because the gap between 已装 in the launcher
and 已改 in the tree is what made them look like four.

**The two organizer bars lose 撤销 and 重做.** `OrgBar` drew five action buttons
over a title that had to be given a minimum width to survive them; it draws three.
The pair was put there as the keyboard-free way to walk an organizer edit back,
and it comes off because this shell already owns a better-shaped one — the
floating bar, which says the action it is taking back. A grey arrow in a toolbar
answers 「some last thing, maybe」; 「任务已完成 / 撤销」 answers the tap that was
just made, which is the only question a user holding a phone is asking. The title's
`widthIn(min = 56.dp)` floor goes with the buttons that required it.

The document's bar (`Area.Pages`) keeps its pair, on purpose: there the typing *is*
the page, so the toolbar is the only surface a walk-back can live on. 收件箱 and
任务 are lists, and a list's verbs have a bar.

**A tick gets that bar.** Completing a task — the row's checkbox, the detail page's,
the ⋯ menu's, or 多选's 完成 — now offers 撤销 the way a delete does. The two are
**not** the same mechanism, and the difference is why this is a decision rather
than a line of code:

- A **delete** is optimistic. Nothing is sent while the window runs, so 撤销 drops a
  write that never happened, and the row is hidden by *filtering the projection*
  (`pendingDelete.ids`) rather than by pretending.
- A **tick** cannot be optimistic the same way. The row has to move for the tap to
  feel like anything, and moving it before the write means the projection would
  have to answer 「is this done」 from two truths at once. So the write lands and
  撤销 writes the **inverse** — `orgTaskDone(id, !done)` for every row the bar
  covered, which is why a batch's bar holds a set of ids rather than one.

**One host, one bar, newest wins.** That is the second half of the decision, and it
is why `deleteToken` became one shared `undoToken` counter: with a single
monotonic source, "the offer the user is looking at" is decidable — the higher
token. `QuireViewModel.undoBar` is read rather than stored, because the two windows
stay independent states and the bar is the one question over them. A second effect
that dismissed the bar when its own window closed would have dismissed *the other
one's* bar too — one driver keyed on the winning token is what keeps a tick from
silently eating a delete's window and dropping a row the user meant to keep.

**The two windows are different lengths.** `DELETE_UNDO_MS` is 3 秒 and is a
deadline: after it the row is really gone. `CHANGE_UNDO_MS` is 5 秒 and ends with
nothing happening at all, so it is allowed to be the longer, finger-sized window —
read a bar, aim at the word in it. Both bars are `Indefinite` and both timers are
the view model's; two clocks disagreeing about the same row is the bug this whole
section is shaped around.

**The menu's door is called 详情.** 打开 became 详情 on a note's ⋯, and 打开详情
became 详情 on a task's, so the two menus word the same door with the same
character. 详细信息 is untouched and still means the metadata sheet — the two are
deliberately not synonyms, and a user asking for 「详情」 got the page.

**Context.** The build in the launcher is 0.6.6; ADR-0031's round is in the tree and
not in it. Two of the four asks were that round's own work — a tap on a card lights
the row and stops there, and the back gesture closes the note page instead of
leaving the app (QuireApp's handler chain: capture overlay → 多选 → note page →
task form → destination, with 收件箱 with nothing open still handing the gesture to
the system). They are confirmed here rather than redone.

**Consequences.**

- **The stated price:** with the pair off both bars, a mistyped note body or a
  moved 截止日期 on an Android phone without a keyboard cannot be walked back by
  touch. The bar answers ticks and deletes; the core's per-area stack is now
  unreachable from this shell's touch surface, and `Bridge.orgUndo` / `orgRedo`
  stay only as the protocol's face. The document keeps its buttons, so the surface
  where editing actually happens kept its pair.
- The tick's bar does not stack: ticking A then B leaves the bar holding only B, so
  A's tick goes back through 撤销 of nothing and stays put. That is what one bar
  costs, and it matches what a delete's window already does.
- `View.orgCanUndo` / `orgCanRedo` still ride the reply and are now read by nobody
  in Kotlin. The Rust side keeps the stack and the flag for what the desktop reads.
- **No test covers the bar.** It is a `LaunchedEffect` over `SnackbarHostState`, and
  this shell's unit tests are pure projections (`OrgModelTest`, `MarkdownTextTest`)
  with no Compose runtime on the assertions. The three things that would need a hand
  on a device: the tick's bar appears and its 撤销 puts the row back; the batch bar
  unticks every row it covered; a tick landing inside a delete's window replaces the
  delete's bar without committing anything early.
- 回收站's ⋯ still carries only 恢复 and 彻底删除, so a binned row cannot be read —
  naming the door did not put it in the bin's menu. Out of this round's scope.

## ADR-0032 · 打开应用就在同步，Wi-Fi 下是最激进的节奏

The user asked for two things in one sentence, and they are two decisions: the
desktop stays aggressive unconditionally, and this shell becomes aggressive
**when it is on Wi-Fi** — with sync on from the moment the app opens, not after a
visit to a settings page.

**Sync starts at launch.** The engine used to start when the 同步 page was
opened (`syncState`), so a phone that never visited that page was not on the LAN
at all — 「我不需要我到同步设置中才开启同步」. A new `syncOpen` op starts the
engine, and `QuireViewModel.init` sends it right after `bridge.open`. It is
deliberately a *separate* op rather than a side effect of `syncState`: the launch
sequence is not a page, and a start that rides on a page's read is a start that
can only ever happen from that page. The page's own `openSync()` is now just a
refresh plus a pump. The transport watcher is registered in the same coroutine
rather than in `init` itself — a dispatch before `open` lands is answered
「the library is not open」, which would surface as an error banner nobody can act
on.

**The cadence follows the transport.** `Network.isOnWifi` /
`Network.observe` answer from `ConnectivityManager` (the one fact with no Rust
side — hence `ACCESS_NETWORK_STATE`, a normal permission with no prompt), and
the answer rides the bridge as `syncTransport`. On Wi-Fi the timer runs at
`AGGRESSIVE_INTERVAL` = 10 秒, the desktop's own number, so on a home LAN the two
shells are indistinguishable. Off Wi-Fi the stored interval stands and nothing is
invented for it: mobile data is the reason the policy is conditional at all.

Three decisions are inside that, and each one is a choice rather than a detail:

- **The default route, not the radio.** "Is this phone on Wi-Fi" is asked as
  whether the *default network* has `TRANSPORT_WIFI`, not whether a Wi-Fi
  interface exists. A phone can hold a saved SSID while its default route is
  cellular; asking about the interface would then dial the LAN over mobile data
  every ten seconds, which is the exact outcome the whole mechanism prevents.
  `NET_CAPABILITY_VALIDATED` is deliberately *not* required — a LAN with no
  internet behind it is still a LAN, and both devices are on it.
- **The override is one-directional.** On Wi-Fi, `min(chosen, 10)` — a stored
  「30 分」 does not hold the timer back, because the setting cannot be right
  about the transport. A chosen value *faster* than 10 still stands; the rule
  owns the ceiling, not the floor. Each direction is pinned by a test.
- **Arriving on Wi-Fi rounds at once** (`kick`). Otherwise connecting to Wi-Fi
  would install the aggressive cadence and then make the user wait out the tail
  of the relaxed window it had already started — the wait the aggressive cadence
  exists to remove, still being made.

**The 10 秒 preset stopped being a lie.** `MIN_INTERVAL` was 15 while the
page's own fastest chip read 「10 秒」, so choosing it stored 15. The desktop had
the same defect in the second of its two clamps (`on_sync_interval_set` still
`.max(15)` against a store flooring at 10). Both are fixed, and both are pinned
by a test rather than left to agree by inspection.

**The page shows the number in force.** `effectiveInterval` and `onWifi` ride
the view beside the stored `interval`, so a chip reading 「30 分」 over a
10-second timer is not drawn as if it were the timer. The banner that promised
「停留在本页面即会开启广播发现」 was the page describing the old rule and is now
false.

**Consequences.** This shell needs `ACCESS_NETWORK_STATE`, and it holds the
`on_wifi` fact with the policy that consumes it in `crate::sync`
(`sync_effective_interval`), not in Kotlin — the transport is data, the cadence is
a decision. Backgrounding still stops the pump, so the aggressive cadence is a
foreground claim; that is unchanged and still the honest limit. Off Wi-Fi the
10 秒 preset is still selectable, still stores 10, and simply runs at 10 on a LAN
if one turns out to be reachable — the conditionality is about not spending the
battery, not about a hard block. Four tests pin this
(`opening_the_app_is_what_starts_sync_not_visiting_the_page`,
`the_cadence_follows_the_transport_not_the_chip`,
`a_faster_choice_than_the_floor_still_stands`,
`the_fastest_preset_is_the_number_it_says`).

## ADR-0031 · 单击只选中, the menu's two words, and a settings sheet you can copy from

The desktop's ADR-0135…0138 round, from this shell's side — the debt its PLAN
named at the end ("compose 那一半是欠着的"). Three of the four decisions have a
touch half; the fourth (单实例) is a property of a desktop window and has none.

**A tap on a note card lights the row and stops there.** The note page is
reached through the ⋯ menu, which gains the pair the desktop's carries: 打开,
and 详细信息 — which now opens the page with the sheet already up. The open
note and the lit row are **two values** in the view model (`orgNoteSel` /
`orgNoteLit`), which is the whole mechanism: the list paints `selected` off the
lit one, the page gates on the other, and no value a tap writes can raise a
page. The desktop's reason travels whole — a click that raised the page over
the list made the list something you leave five times to read once — and the
touch form of "two asks are two words rather than one gesture that had to
guess" is the card's always-drawn ⋯, the affordance a finger has instead of a
right-click.

**The highlight follows the question.** Opening a card's ⋯ moves the light to
that card, because every verb in the sheet acts on the row it was opened for.
← (and the back gesture, see below) puts the light down with the page: closing
it is putting the selection down.

**详细信息 becomes reachable from the list.** It used to live only under the
page's own ⋯ — below a body that can be eight cards tall, which is exactly
where a question about a row's dates and 编号 is least findable. The desktop
worded it the same way. 复制唯一 ID joins the menu beside 复制内容: the name a
指令 batch and a sync round answer the row by, cut out of the line 复制内容
already carries.

**The back gesture closes the note page.** It never did — on 收件箱 with a page
open the gesture fell through to the system and left the app. That was a latent
gap while a tap opened the page; with opening behind a menu it is the difference
between a two-gesture round trip and losing the app, so the page joined the
handler's chain (capture overlay → 多选 → note page → task form → destination).

**The settings sheet's strings come off the glass.** The 关于 block is wrapped
in a `SelectionContainer` — long-press selects, the system's copy bar does the
rest — and gains the line it never had: **版本**, read from the package manager.
The desktop's ADR-0135 is the same decision from its side, down to the reason:
the strings a user is asked for about the app are exactly the ones a plain
`Text` could not give. The headers stay chrome.

**The tag column (ADR-0138's desktop half) was already here.** That ADR
restored, from behind the desktop's own ADR-0118, the half a chip strip "could
not hold": one level of the path, an explicit way out, a count per tag, 反向筛选
per row. This shell never removed that half — M2.9 built it as the chips row and
the 筛选条 (one level with subtree counts, ↑ 返回上级, ✕ clearing both halves,
the hidden paths spelled out), and M2.95 added the ⊖. The column is the
desktop's *form* of the same nav; a phone's width is where the strip is right.
Nothing was owed here, and saying so is the record.

Context: 桌面端这一轮的 ADR-0135…0138,其 PLAN 结尾点名 compose 那一半欠着.
The task half is untouched, on both ends: a task row's tap is its open, and the
desktop's ADR-0137 never said otherwise.

Consequences:

- 打开 stops being a synonym for the tap and becomes the *only* way in from the
  list — two gestures where one was. That is the price the desktop already paid,
  and the page is one ⋯ press away from the row being read.
- Every `orgSelectNote` writes the 详细信息 flag, so a jump from an open page to
  a comment or a parent cannot inherit the sheet the arrival before it asked
  for.
- The bin lights its rows off the same value — 回收站 is the same list turned
  over, and pointing at a binned row is the same question.
- The back chain grew one arm; 收件箱 with nothing open still hands the gesture
  to the system, which is what keeps it the bottom of the stack.
- `a_tap_lights_its_row_and_the_open_note_lights_nobody` pins the projection
  half: the lit row is the only lit one, the open note lights nobody, and the
  bin lights the same way.
- **Named, because it is the round this one answers:** the desktop's own click
  handler still writes the value the overlay's gate reads (`on_org_note_selected`
  → `org_selected_note`, which `rebuild_organizer` fills `org-note-detail` from),
  so its "selects and stops there" is the ADR's prose and not yet its code. This
  shell implements the prose — two values, and the gate reads only the open one.

## ADR-0030 · 配对 is gone, the lists take a pull, and a selected filter is not an accent

Three things; the first is the same decision the desktop's ADR-0128 records, from
this shell's side.

**配对 is gone.** `Job::Discovered` records an announced device with
`paired: true`, and the inbound-push gate in `sync_pump` asks the only question
still standing: have we ever heard this id? A push from an address that never
announced is still refused. The 同步 page's two lists — 已配对的设备 and
已发现的设备 — are now one, 本网络上的设备, with a single 立即同步 per row; the
排序 became **online first** rather than paired first, because with pairing gone
the old key would have put the device actually on the network second.

`sync_now` no longer filters on `paired`, and `peers_due_for_a_round` does not
either. `Bridge.syncPair` stays, unused by any screen: a peer on an older build
can still send it, and `/sync/pair` is part of the wire protocol in quire-core, so
deleting one end would break a peer's round rather than tidy anything.

**收件箱 and 任务 take a pull to refresh**, wrapping each `LazyColumn` in
`QuirePullRefresh` — a `NestedScrollConnection`, no new dependency.
Material 3's own `PullToRefreshBox` is the right widget and is not available
here: it landed in material3 1.3 and this build is on compose-bom 2024.06.00, so
taking it means bumping the BOM under every screen to get one gesture. The
contract it keeps: it pulls **only** at the top of the list (past row 0 every
delta is handed back, so an upward scroll is the list's own fling and nothing
here touches it), the drag is rubber-banded and capped, and the list itself
rides down with the drag so the gap above it is the pull made visible — the
indicator sits in that gap instead of being buried under row 0. The gesture is
**not** gated on `busy`: the sync's background timer sets that flag too, and a
pull that only worked between rounds would read as broken. Instead a pull of the
user's own sets a hold, and the spinner stays out until `busy` falls — floored so
a pull that starts no round does not flash, and capped so a round that never
answers cannot pin the list down. The board is left alone: its columns scroll
sideways and a vertical pull there is a different gesture with a different
meaning.

**A selected filter chip is neutral.** `OrgChip`'s selected fill was
`surfaceSelected` — 22% accent, a blue plate for 全部笔记, which is lit by
default. It is now `surfaceHover` with a border, matching the desktop's
`OrgFilterChip` change in the same pass. `SyncState.devices` replaces `peers` and
`discovered` as the two accessors the page used.

Context: 去掉配对功能，只要拿到软件的在局域网内的就自动互相拉推 · 安卓需要下拉刷新 ·
全部笔记的蓝色背景太显眼了. The reason removing pairing is cheap here is the same
one on the desktop, and it is worth writing down in both places: the
announcement is an unkeyed JSON string carrying `{id, name, kind, port}`,
broadcast to the whole broadcast domain every four seconds, and the listener
writes whatever arrives. A pairing step was a question asked twice. The blast
radius widens from *a process that announces itself* to *anything that can reach
5878*; the user chose that.

Consequences:

- `peers_due_for_a_round` is asked by both the timer and the button, so a
  hand-started round and a background one can never disagree about who is
  reachable. `every_device_in_the_peer_book_is_a_rounds_candidate` pins the
  upgrade path: a peer book written by an older build can hold `paired: false`
  rows, and nothing rewrites that flag now.
- The pull and the button both call `syncNowAll`, so a pull on a device that has
  heard nobody produces the same honest 「还没有别的设备出现在这个网络上」 the
  button would — not a silent no-op.
- `the_refresh_op_is_spelled_the_way_the_button_sends_it` still passes, and
  `sync_now_all`'s own test now asserts the new wording; a test still pinning
  「还没有配对任何设备」 would be pinning a dead concept.

## ADR-0029 · 收件箱 and 任务 carry a 刷新, and it is a round with every device

Decision: both organizer bars get a `Refresh` icon that starts **one round with
every paired device** — not a reload of the local list, and not a round with one
named peer. `Request::SyncNowAll` → `Session::sync_now_all()` is the new
no-argument door; `Bridge.syncNowAll()` and `QuireViewModel.syncNowAll()` carry
it to the screen. The per-peer `syncNow` stays, for the 同步 page's 立即同步 row,
where a named device is exactly what is being asked about.

The target rule moved out of the auto-sync timer into
`Session::peers_due_for_a_round`, and the timer now calls it — so a hand-started
round and a background one can never disagree about who is reachable. This
shell's version carries two filters the desktop has no need of (`p.id != me`,
`!p.ip.is_empty()`), and unlike the desktop's it **returns the paired peers it
had to skip, by name**.

Context: the request was 弄个刷新功能，刷新同时绑定同步. The "同时绑定同步" is the
whole of it — reloading a list that is correct but incomplete is
indistinguishable from not reloading, and the round is the only thing that makes
it complete. A per-peer round is the wrong shape: the press means "a note of mine
is not here", and which of the devices has it is a question the user did not
ask. A per-peer round is also a per-peer failure, which is the wrong thing to
hand someone holding a phone that has been asleep and is only just back on the
LAN.

Consequences:

- The icon is drawn only when `SyncState.peers` is non-empty. A 刷新 whose only
  possible answer is "还没有配对任何设备" is a button in the way, and pairing
  happens on the 同步 page.
- `sync_now_all` calls `sync_ensure()` first, which `sync_now` does not. The
  button lives in the organizer, not on the 同步 page, and a session that has
  never opened that page has never started the engine — so without it the round
  would be sent to a channel nobody is reading. This is a real consequence of
  moving the door off the 同步 page, and it is why the two are not the same
  function.
- A round in flight swaps the glyph for a spinner, matching the 同步 page's own
  bar, so "it is working" looks the same in both places — which is the point of
  having it in two.
- A paired-but-offline device is named in the status line as skipped. The timer
  still skips it silently — nobody is waiting on a tick — but a hand-started
  round that quietly sat a device out is the round that looks like it worked.
- Not done, and deliberately: a 刷新 on the 页面 area. Pages already re-project on
  the same `ApplyRemote` path the organizer uses, and the document surface is
  not where stale data was the complaint. The weighed alternative — pull-to-
  refresh on the organizer lists, as the reference app has it — costs a gesture
  recogniser that fights the lists' own scroll, and a phone is a place where a
  missed note is expensive enough to spend a permanent icon on.

## ADR-0028 · Devices are found on the LAN, and there is no by-hand address

Decision: the 按地址添加 row and its 配对 button are gone from the 同步 page, and
`Cmd::ProbeAdd` / `probe_add` are gone from `quire-core`. A device appears in
**已发现的设备** because its announcement was heard, and is paired from that row;
that is the only door onto the LAN.

Context: the row was there because UDP broadcast reception is not guaranteed on
every Android device (there is no multicast lock) — a network that filters
broadcasts left the list empty and the only way forward was to type the other
device's address. It worked, and it made the app ask the user a question the
network should have answered: the address of a device they are holding in their
other hand. It also hid a real failure — with the door present, "discovery did not
hear anything" is a state the user can work around instead of a state worth
fixing, which is how it stays broken.

Consequences: on a LAN where announcements do not arrive, this shell now offers no
way to sync, and the honest answer is the list being empty rather than a field.
Bringing the door back is a row and a command, not a redesign, if that turns out
to matter; the alternative that was weighed and not taken is keeping the row but
filing it under 设置 as an advanced door, which keeps the workaround without
advertising it as the normal path.

## ADR-0027 · The merged snapshot this shell pushes names this device

Decision: `sync_apply_remote` stamps this device's identity over the merged
snapshot before answering with it (`merged.device_id = me.id; merged.device =
me.name`), exactly as the desktop shell's apply already did.

Context: `merge` carries the *remote* snapshot's identity forward — the merged
document is a description of the peer's library plus ours, so its `device_id`
stays whoever sent it to us. That value is fine on the way in and wrong on the way
out: the answer to a pull is also what this shell **pushes**, and the desktop's
server refuses a push whose sender is not in its peer book. The result was a
visible, recurring failure on the 同步 page — `push answered 409: TEST-DESKTOP
推送了快照但未配对 — 已拒绝` — because the desktop was being told it had pushed to
itself. The data still converged (the pull half had already landed, and the
desktop's own rounds pull), so this cost the round's *report*, not its content;
that is exactly why it took a real two-device run to find.

Consequences: both directions now report success, and the shadow this shell stores
names the same device the peer will see in the push. Found by pairing a real
tablet with a desktop on the same LAN, not by a test: the unit tests drive
`sync_apply_remote` and never look at the identity it returns.

## ADR-0026 · The organizer holds this device's id, and its funnel stamps the revision

Decision: `Organizer` gains a `device: String` (set by the session once at `open` and
carried across `reload_in_memory`), and its two funnels — `apply` and `apply_all`, the
only ways a command reaches `core::command::exec` — stamp the row they are about to
write with a fresh **revision** before planning it:

```rust
fn stamped(&self, mut cmd: Command) -> Command {
    cmd.stamp_rev(&self.rev());   // organizer::rev(now_millis(), &self.device)
    cmd
}
```

A new `now_millis()` sits beside `now_secs()`. The `before` half of an update is
deliberately not stamped; the sync apply does not stamp at all, because its rows come
out of the merge with the revision already decided.

Context: core ADR-0004 keys `notes` and `tasks` on their 唯一 ID and settles two copies
of one row by the newer revision, and that only works if every write carries one. This
shell creates and edits those rows from a dozen call sites — ＋, a field on blur, 指令's
batch, the bin verbs, a list's delete that moves its tasks — and the module note
already says all of them pass through one funnel, so the funnel is where the stamp
belongs rather than a rule every call site has to remember.

Why the id lives on the `Organizer` and not on the session it belongs to: the stamp
happens *inside* a method that already holds `&mut self` over the catalog, and an id
read from a `settings` row would mean reaching back through the session on every
keystroke. Read **once** at open, it also cannot change between two writes of one
session — a device whose id moved under it would order its own two writes arbitrarily.

Consequences: the same as the desktop's ADR-0125 — `edited` keeps its meaning (a bin
and a restore still do not restamp it), the timestamp is the wall clock in
milliseconds because a revision is compared with a peer's rather than with this
session's own clock, and the `before` half is left alone so one 撤销 puts a row back
looking as old as it was. Pinned by
`the_funnel_stamps_the_written_row_and_never_the_before_half`.

## ADR-0025 · A database block is not a database row: the veto reads rows only

Decision: `unsyncable` answers `Some` for one condition — this device's own
attachment **rows** — and the `has_database` clause that scanned
`state.blocks` for a `Database` kind or a `db_ref` is gone. The module note and the
同步 page's foot line say what still does not cross: a table's *contents* and an
attachment's *bytes* stay on the desktop, and a table shown here is the ▦ placeholder
`ui/BlockKinds.kt` already draws.

Context: this is the bug the user felt as *"手机端和电脑端的同步…好像不太好"*. The gate
is consulted **before `Engine::start`**, and `Some` there means no worker thread, no
listening socket, no UDP announcements, no pairing — and `sync_export` consults it
again on every round. So a single successful sync with a desktop that held a table
anywhere in its library wrote a `db_ref` block into this device's file (harmless by
itself, and drawn as a placeholder) and switched this device's sync off from that
round onwards, with a message telling the user to go and sync with the desktop they
had just synced with. The desktop side of that pair was already safe: its
`peer_carries_the_whole_library` gate answers a phone's silence about databases with
its own rows (desktop ADR-0122), so the *rows* were never in the round's danger. What
was in it was the *block*, which is not a row.

Consequences: the veto's remaining clause is the case no other half can cover — a
library that arrived with attachment rows in it (a desktop's file copied onto the
phone, which `replace_all` deliberately leaves alone) would offer a peer a row whose
bytes `Job::AttachmentBytes` answers empty for, and renumber the blocks that name it.
The two merge allocators that the module note says are constants (`next_db`,
`next_property`, `next_record`, `next_view`, and `next_attachment`) stay constant for
the same reason as before, now stated where it is true: this build answers
`databases = []` and inbound rows of both collections are dropped at the door, so
neither half of a merge can hold one — with the attachment clause as the second half
of that argument rather than the whole of it. A user who opens a *desktop* library on
this device now syncs its pages, blocks, notes and tasks and sees its tables as
placeholders; that is a narrower refusal than the one it replaces, and the foot line
tells them which part they did not get. Covered by
`a_peers_table_does_not_switch_this_devices_sync_off` (the block travels, the rows do
not, the page still offers a round) and the rewritten
`a_library_this_build_cannot_carry_is_refused_rather_than_half_synced`, which is now
about one clause instead of two. **Honest limit**: a phone that was already poisoned
by an earlier build recovers on the next launch of the 同步 page, because the gate is
re-read at `Sync::start` — nothing here rewrites its stored blocks, which is the point
of a veto that stopped reading them.

## ADR-0024 · An inbound snapshot is trimmed at this door, not refused

Decision: `sync_apply_remote` clears `databases` and `attachments` off a **clone of
the inbound snapshot** before the merge, logs how many rows were dropped, and merges
the rest. The round answers `Ok`, and the rows never enter the shadow this device
agrees to. An inbound **push** from a device that is not in the peer table as paired is
still refused outright.

Context: the old answer was `Err("这个版本还不同步数据库/附件")` → HTTP 409, which
meant a desktop-initiated round failed **as a whole**: its pages, its notes and its
tasks went unsynced along with the tables, and the user saw 同步失败 with a message
about a feature they were not trying to use that minute. Refusing was also the wrong
shape for the hazard. A merge reads absence as a deletion, so what has to stay out is
the *shadow* — a shadow holding a database this store cannot write would read, next
round, as "this device deleted it".

Consequences: dropping at the door keeps both properties, and the accepted attachments
case is the one that mattered most: `sync_unsyncable` refuses to export a library that
carries attachment rows, so a single friendly round that wrote them here would have
disabled this device's sync for good — the same trap ADR-0025 removed, arriving from
the other direction. The peer book is what makes the push rule enforceable: the core's
server invents a `PeerRecord` for whoever POSTs, marking it `paired: true` on the
strength of the snapshot naming itself, so the request cannot vouch for itself and this
shell is the only place that can ask whether the device is known at all. (The desktop's
pump asks the identical question — same hole, same answer.) Covered by
`an_inbound_database_or_attachment_is_dropped_rather_than_refusing_the_round`; the
409-vs-merge difference is a wire behaviour no headless test reaches, so the assertion
is on the shadow and on what this device exports afterwards.

## ADR-0023 · The OS-open path: an address leaves through ACTION_VIEW, behind the core's allow-list

Decision: the shell gains `QuireViewModel.openUrl`, the Compose half of the
desktop's `open_link`. A `quire://page/<id>` address is the document's own and is
followed in-app; anything else is handed to an `Intent.ACTION_VIEW`, but only
after two string rules the desktop already applies:

- `withScheme` gives a bare domain (`example.com/a`) the `https://` scheme the
  link dialog would have given it, so it opens the page rather than failing as a
  relative path.
- `isOpenable` lets through only `http` / `https` / `mailto` — the same three
  schemes `quire-core::embed::is_openable` keeps — so a `file:` or `javascript:`
  address a document carries can never reach an Intent that would *act* on it.

Its first caller is the **embed card**: a placeholder `embed` row now opens its
address on tap, which is the direct analogue of the desktop card's one button.
There is no HTML here either — the app stores no HTML and draws none (desktop
ADR-0119), so a URL is the browser's or the mail app's to render.

Context: the desktop shell has had `open_link` for a while (the `is_openable`
gate, `ShellExecuteW`, and the embed card's button), and this shell had **no**
external-open path at all — a grep for `Intent` / `ACTION_VIEW` / browser across
the Kotlin and Rust sources came back empty. The user asked to align the two:
*"compose 端根本没有 OS 打开路径…要对齐得先给它加"*.

Consequences:

- **The allow-list is mirrored in Kotlin rather than asked of the bridge.**
  `is_openable` is a pure three-line predicate with no state behind it, so a JNI
  round trip to evaluate it would be a per-tap call for nothing. The risk is the
  two copies drifting; `LinksTest` pins the Kotlin one against the same cases
  `quire-core::embed`'s own test uses.
- **`FLAG_ACTIVITY_NEW_TASK` is set**, because the Intent is launched from the
  Application context rather than an Activity. A device with no handler for the
  address lands in the same `error` bar every bridge failure uses, with the
  address in the line — never a silent no-op.
- **Inline link marks are not tappable yet, and that is deliberate.** Compose
  1.6.8 (this shell's BOM) has no `LinkAnnotation` for a text field, so a link
  inside a paragraph could only be opened by intercepting taps on the field —
  which competes with the caret and the IME, and this repo's rule is that a
  control which competes with a platform gesture loses (see `BlockRowView`'s own
  note on the handle). The embed card, which is not a text field, is where the
  path is nevertheless real. Revisit on a Compose upgrade that brings field-link
  support.
- **Only `embed` and the in-app `page` are doors.** Images and files show an
  attachment id and open nothing here — neither a URL nor a content URI this
  slice knows how to serve.

## ADR-0022 · The composer inherits the tag filter, and 收件箱 opens it on arrival

Decision: two gaps against the reference app's inbox, both about the tag filter,
closed the same way the desktop shell closes them (its ADR-0117).

**The composer is seeded, not empty.** `openNoteComposer` stops writing `""` and
calls `composerSeed()`, which is the reference's own priority order — the draft
already in hand, else the tag filter as `#<org-tag> ` — and `openTaskComposer` uses
the same function, so the two ＋ buttons cannot drift. 任务's ➤ also *merges* the
filter into the row it commits (`taskTags`: the `#tokens` in the line, plus the
include path if it is not already among them), which is the reference's
`(tags + listOfNotNull(currentTag)).distinct()`. The merge is what makes the
pre-fill more than a suggestion: a task added while looking at 工作 stays in 工作
even if the preset was edited away, and the board column's ＋ gets the same tags.
Because the field may already hold text, `CaptureOverlay` seeds its
`TextFieldValue` with `TextRange(vm.orgDraft.length)` — a caret at 0 would put the
next keystroke in front of the preset and file the row under a token that never
started with `#` (the pre-existing task pre-fill had exactly that bug).

**打开笔记页时自动弹出输入框** becomes a row in Settings (under 笔记), backed by
the library's `notes.auto_input` row: `openNotes` opens the capture overlay after
its reset when `autoInputOnStart` is true, and the switch round-trips through the
bridge (`setAutoInput` → `Request::SetAutoInput`) so the desktop shell reads the
same value. Read as **on** when the row is absent — the shipped default, and the
reason `set_auto_input` is only ever written to turn the behaviour off. 任务 has no
such setting, because the reference does not give its todo page one.

Context: the user compared both shells against `aw-android-native`'s inbox and
named exactly these two — "在筛选了标签以后，打开输入框，发现里面没有预填筛选的标签"
and "当打开这个笔记页面的时候，它默认会弹出输入框准备好输入，而且这个可以在设置中
关掉". The reference has `showQuickNoteDialog`'s
`val preset = currentTag?.let { "#$it " } ?: ""` with an in-progress draft winning,
and `InboxPrefs.autoInputOnStart` read from
`InboxFragment.onViewCreated`'s `view.post { showQuickNoteDialog() }`. This shell
already had the *task* half of the pre-fill and neither half of the rest — and the
note half is what the user was looking at.

Consequences:

- **`openDestination` still closes the composer, and `openNotes` re-opens it.** The
  auto-open has to run *after* the reset, which is why it lives in `openNotes`
  rather than in the drawer callback (where `openNotes` would cancel it) or in
  `openDestination` (where 任务 would get it too).
- **Only 收件箱 auto-opens.** `openTasks` is untouched: the reference reads the
  preference only in `InboxFragment`, and inventing it for the todo page would be a
  behaviour the app being ported does not have.
- **The draft wins over the filter.** `composerSeed` is the reference's "cached
  draft > tag preset", and it is what keeps this shell's promise that a sheet
  dismissed mid-sentence loses nothing (ADR-0015) — a ＋ that overwrote the draft
  with a preset would eat the sentence.
- **The setting is the library's, not the device's.** It is a `SettingSet` row like
  `theme`, sent back in the view as `autoInput`; the desktop shell reads and writes
  the same `notes.auto_input`. A phone and a desktop on one library therefore agree
  about it, which is the only reason it is not a `remember` in `Shell`.
- **The board's ＋ merges too.** `orgQuickAddTo` goes through `taskTags`, so a tag
  filter keeps applying on the board — where the chip row is hidden but the filter
  is still what the rows were projected through.
- **No core change.** The key is a shell-level settings row, spelled the same on
  both sides with a comment naming the other shell, exactly as `recents` and
  `theme` already are.

## ADR-0021 · The palette is ActivityWatch's twelve, chosen by name, and the window is a ramp

Decision: this shell stops having two palettes and starts having a catalog.
`ui/Theme.kt` gains `ThemePalette` and `ThemeCatalog` — the twelve rows of
`activitywatch/aw-qtui/src/theme.h`'s `kThemes[]`, field for field, and the same
twelve the desktop shell ports into `ui/Colors.slint` — and `QuireColors` becomes
*derived* from one row by `colorsFor`, following the desktop's derivation token
for token (`textSecondary = lerp(fg, fgMuted, 0.55)`, `accentSoft`/`accentText`
= tints of the accent over the theme's own page, `borderStrong = lerp(border, fg,
0.14)`, …). Four rows (`jade`, `deepblue`, `twilight`, `crimson`) carry a page
ramp; the other nine set `grad2 == bg`, so one `Brush.verticalGradient` draws both
kinds.

The window is painted on that ramp: `QuireApp` wraps everything in
`Box(background = pageBrush(palette))`, the `Scaffold` goes
`containerColor = Color.Transparent`, and the page bodies draw no fill of their
own. The top bars keep `colors.background`, exactly as the desktop's title bar
does, so the two shells put the ramp in the same place.

`system` stays, and is now the *only* id that is not a palette: `resolveTheme`
maps it to `midnight` or `light` from `isSystemInDarkTheme()`. Settings' three
text rows (跟随系统/浅色/深色) become a swatch grid — `ThemeSwatch` paints each
palette's own ramp in its own ink, so the grid is a preview rather than a legend,
which is the construction AW's own Android picker uses.

Context: the desktop shell is a port of ActivityWatch and this shell is the
desktop's sibling, so when the desktop adopted AW's theme table ("照搬 AW 多主题
系统", 双端都要) this shell had to get the same table or the two would disagree
about what "dark" means. They read the *same* `theme` row out of the same
`quire.db`, so a theme picked on the phone is the theme the desktop opens in —
which is also why the ids, not the colours, are the contract.

Consequences:

- **The stored value is an id both shells know.** `set_theme` in the bridge
  validates against the catalog plus `system` instead of `light|dark|system`, and
  `dark` — what the previous shell wrote — is rewritten to `midnight` rather than
  rejected, so a library left dark does not snap to the default. A library with
  no `theme` row now opens in `midnight` rather than following the system.
- **跟随系统 survives, narrowed.** It was the default; it is now a choice, and it
  resolves to `midnight`/`light` rather than being a palette of its own. Matching
  the desktop, which resolves the same id the same way.
- **One ramp, one surface.** The `Scaffold` being transparent is what makes the
  gradient themes continuous; without it each screen's fill would restart the ramp
  and the four themes would show a seam per pane.
- **Nothing else changed.** Every screen already read
  `LocalQuireColors.current`, so the catalog reaches all of them through the same
  composition local — `ADR-0015`'s instant capture overlay included.
- **`LocalThemePalette` exists** so a caller can paint a ramp it did not compute;
  the settings sheet uses it to preview 跟随系统 with the palette it currently
  resolves to.

## ADR-0020 · 回收站 is a mode of the page, and a delete is a stamp

Decision: this shell has a **回收站** (core ADR-0003). The overflow's 回收站 item
flips a session flag; the page then lists the *binned* half of the catalog, the
title says which one is showing, each card's or row's ⋯ carries **恢复** and
**彻底删除**, and the overflow offers **清空回收站**. The 🗑 and the selection bar's
删除 now stamp `deletedAt` (one `orgDeleteNote` / `orgDeleteTask`, which the bridge
now routes to `trash_note` / `trash_task`) instead of removing the row; only the
purge — and the emptying — remove one.

**A mode, not a destination.** `orgBin` is a `QuireViewModel` flag, so it survives a
rotation and writes nothing, like every other "what am I looking at" here. It is not
a fourth drawer entry: the bin is the *page* turned over, so it shows the half the
user is standing on and its own two verbs are on that half's rows.

**`OrgModel` learns one question.** Every projection that draws a list — notes,
tasks, the board, the footer, the smart counts, the list chips, the tag row, the
comment count — moved to the live half of the catalog; `binNotes` / `binTasks` /
`binCounts` are the other question. That is why the accessors exist in core rather
than here: the collection is core's, so "which half of it" is core's question to
answer (core ADR-0003).

Why: the README has carried this as the missing piece since the organizer landed —
"a real 回收站 needs soft delete in `quire-core` (a column, the store, the merge), a
settings page, and restore/purge". The delete's only way back was the three-second
撤销 bar, which expires; now it is reversible twice over and the second door does
not.

Consequences:

- **One 撤销 each.** Trash, restore and purge are ordinary one-row commands, and
  清空回收站 is one `exec_all` batch — so the whole bin empties and refills in one
  space, exactly as a batched delete already did.
- **`edited` does not move.** A trip to the bin is not an edit of a row's content,
  so a restored note does not read as freshly written.
- The **search box applies to the bin** and nothing else does: the smart views, the
  list chips and the tag row are all questions about a *list*, so they are not drawn
  while the bin is open, and picking one closes it. 多选 leaves with it, because a
  pick is a set of rows on a list.
- **A binned reply leaves its thread** and a binned task leaves its list's chip
  count: the count of a thing nobody can see is a count that disagrees with the list.
- 指令's `delete` now means *bin* and a new `restore` action is its mirror; the
  templates say so.
- **A core rev bump** (`4899857 → fbfdaca`) carrying the tombstone, the `live_*`
  accessors and **snapshot version 2 → 3** — so the desktop shell ships with this
  one, and an older peer refuses the sync rather than resurrecting deleted rows.
- **Still not here**: an automatic empty-the-bin policy, and any history — the bin
  knows *when* a row went in, not what it used to be.

## ADR-0019 · The AI round trip and the filter's other half

Decision: the three things the desktop shell had that this one did not —
**反向筛选**, a 复制 that carries a **唯一 ID**, and **指令**'s paste-back — are done
here, all of it shell-side.

**反向筛选.** `QuireViewModel` gains `orgExcluded: Set<String>` beside `orgTag`, and
every projection that takes an `exclude` — which has been in `OrgModel` since ADR-0018
but was always handed `emptySet()` — is now fed it. Each tag chip carries a **⊖** that
toggles its path in the hidden set, the hidden paths are spelled out under the
breadcrumb, and the bar's ✕ clears both halves. `OrgModel.tagChips` takes an `isTask`
flag, and the 任务 page gains the tag row it never had — the tasks' own tags, not the
notes'.

**复制 carries a 唯一 ID.** `OrgModel.noteCopyText` / `taskCopyText` are the desktop's
`org_note_copy_text` / `org_task_copy_text`, kept identical in shape, and every copy
verb goes through them: the selection bar's, 全部's, a single row's, and the tasks'
three new ones (复制 / 复制全部 / a row's 复制).

**指令.** `orgRunCommands(isTask, json)` is the bridge's `orgCommands` — already
implemented and tested in `rust/src/org.rs` — reached from a paste dialog behind each
page's overflow, with the desktop's `NOTE_COMMAND_EXAMPLE` / `TASK_COMMAND_EXAMPLE`
behind 复制示例.

Why: the M2.75 / M2.9 tails named these as the desktop's and not this shell's, and the
round trip is the whole reason the `uuid` column exists (core ADR-0002). Without the
paste door, the 复制 that hands out an id had nothing to answer it, and 反向筛选 was a
projection the UI could never reach.

Consequences:

- **No core change and no rev bump.** Every piece is a shell-layer projection, a
  clipboard string, or a bridge call that already existed, so the library this reads is
  the same one the other shells read.
- The 复制 format is pinned to the desktop's so **one prompt works against either
  shell**: `ID: <uuid>` lines, notes joined by a blank line, a task's 备注 after its
  title. Changing it is changing a prompt, not just a screen.
- **The notice bar is no longer write-once.** It used to adopt the Rust side's notice
  behind a one-shot flag, which suppressed a repeated startup line but could swallow
  指令's own count. It now adopts a line whenever the line *changes*, and 指令 forces
  its line on every run — two identical batches both get to say what they did.
- The ⊖ is a drawn circle-and-bar rather than the reference's `⊘`, for the desktop's
  own reason (no rotated glyph to rely on), and a hidden path's label is struck.
- **Still not here, and still named**: a persistent 回收站, 笔记历史 / 恢复版本, a note
  body that renders its markdown, a repeating task that rolls forward, and a board that
  respects the tag filter (the desktop's board does not either).

## ADR-0018 · 层级标签, 转为待办 and 多选 — the three the reference app had and this shell did not

Decision: three things the reference app (`aw-android-native`) does, done here.

**A tag is a path.** `OrgModel` gains the reference app's own vocabulary —
`tagSegments` / `tagParentPath` / `tagBreadcrumb` / `tagLabel` — the tag filter
becomes a **segment-boundary prefix** match (so `项目` keeps `项目` and `项目/工作`
and drops `项目2`, which a plain `startsWith` would keep), and the chips row shows
**one level at a time**: the direct children of the path being filtered, each with
the number of notes at or under it. A filter bar carries the breadcrumb,
**↑ 返回上级** and **✕ 清除**, which is how a level is left without a chip for it.

**转为待办.** The note's ⋯ turns the note into a task and removes the note.
`OrgModel.taskTitle` is the reference app's rule — the note's own title if it has
one, else its first line with the markdown that opens it stripped, cut to 50
characters — the body travels whole as the task's 备注, the tags come along, and it
lands in 收集箱.

**多选 is a mode.** The toolbar becomes a selection bar (已选 N 项 · 全选 · the
verb · ✕) while it is on, a **long press** on a row starts it with that row picked,
and the ⋯ menu's 多选 starts it empty. The picked ids live in the view model, so a
rotation keeps them and a row a filter hides is still picked when the filter comes
off.

Why: the M2.5 alignment pass named these three as not done (`PLAN`'s M2.5 tail),
and they are the rest of what the reference app's 收件箱 and 任务 screens offer
that this shell's do not.

Consequences:

- **No core change and no rev bump.** The hierarchy is a string convention inside
  the existing `tags` column, so the rows, the wire snapshot and the merge are
  untouched — the two shells and the desktop still read the same library, and a
  half-aligned build cannot corrupt a tag.
- The tag row's number is a **subtree** count and counts a note **once per prefix**:
  two tags under `项目` are one note under `项目`, because the chip has to say how
  many notes tapping it would leave on screen.
- 转为待办 adds **no bridge op**: it is `orgQuickAdd` + `orgTaskNotes`, and the
  note's removal rides the **deferred** delete (`deferDelete`), whose bar now says
  已转为待办 instead of 笔记已删除. So one 撤销 puts the whole conversion back, and
  nothing at all is written before the three-second window closes. The two writes
  are two steps on the organizer's stack, which is what the reference app's two
  sequential requests also leave behind.
- 全选 covers **what the page is showing** — the filter is what the user is looking
  at, and a 全选 that reached past it would be a lie about the rows it lit. A row
  inside its 撤销 window is not on screen and is not in it.
- The board is not selectable: it is a "what is left" view with no room for a
  selection bar, so its cards keep the plain tap and 多选 is the list's.
- **The merge's conflicts reach the page.** `quire-core`'s merge has always answered
  a `conflicts: Vec<String>` — both sides edited the same row, so the local copy wins
  — and this shell dropped it. `sync_apply_remote` now writes one `冲突：…` line per
  conflict into the log the 同步 page draws, which is this protocol's version of the
  reference app's 冲突 list: a row the two devices disagree about is explainable
  rather than mysterious. A dedicated 冲突 list and per-device statistics are still
  not here.
- **Still not here, and still named**: a persistent 回收站, 笔记历史 / 恢复版本,
  reminders, a note body that renders its markdown, and the reference app's cloud
  backup / WiFi transfer. Each needs something `quire-core` does not have (soft
  delete, revisions) or a subsystem this shell has not built (notifications).

## ADR-0017 · The local delivery is a workshop deploy, and it advances the version

Decision: `scripts/deploy-workshop.ps1` (`just deploy-workshop`) bumps
`quire.version`'s patch, builds the signed release APK, commits and pushes that
bump, and copies the APK to
`C:\workshop\quire-compose-<version>\quire-compose-<version>.apk`. The GitHub
publish (`just release-publish`) is unchanged and remains the delivery Obtainium
follows. The two are independent acts, and each one advances the version.

Why a second delivery at all. The workshop is the user's own drop zone: one folder
per release, named `<name>-<version>` (`aura-1.2.6`, `aw-qtui-0.1.36`,
`quire-desktop-0.1.4`), and the desktop shell has deployed into it since its
ADR-0105. Until now the Android shells could only publish, which left the build on
this machine and the build a release names identical by luck — and the APK a phone
is installed from is too useful to live only in
`app\build\outputs\apk\release\`.

Why the deploy bumps, rather than archiving whatever version is current. It is the
desktop deploy's reason in this repository's vocabulary: the folder is named after
the version, so a deploy that did not bump would be a second, different build
silently overwriting the previous release's folder, and the drop zone could no
longer say what was built when. The bump is also the only thing that gets
committed, which is what lets the folder keep saying what it was built from.
Accepted with it: deploying and then publishing moves the version twice, exactly
as it does on the desktop side.

The file inside keeps the release's own name — `quire-compose-<version>.apk` — so
the local copy and the published asset are the same file name over the same bytes,
and either one still identifies its release after being copied out to a phone. The
folder name carries the shell because the drop zone holds several applications and
this family has two Android shells in it (this one and `quire-droid`); a bare
`quire-<version>` would be a name to guess at, which is the argument the desktop
shell's folder name already makes.

Consequences:

- The copy is the **last** step. The bump, the build, the signature check and the
  push all happen before it, so a build or a push that failed leaves no folder
  behind claiming a version that never landed.
- The APK is verified signed before the copy (`apksigner verify --print-certs` —
  the check ADR-0009's publish makes). A missing keystore, which lives in the
  user's own directory and outside this repository, yields an *unsigned* release
  APK that installs nowhere, and the workshop is where one gets picked up from.
- No check against the APK's own `versionName`, unlike the desktop deploy's look at
  the exe's version resource: `gradle.properties` is a configuration input Gradle
  re-reads on every configure, and the script reads the bumped value back before
  building, so the folder's name and the APK's versionName cannot disagree. The
  failure that would be *silent* is the unsigned one, and that is the one checked.
- `quire-droid`, the Slint Android shell, has no workshop deploy and this ADR does
  not give it one — that is a decision for that repository.

## ADR-0016 · 同步 is a destination, and a library this build cannot carry refuses to sync at all

Decision: LAN sync gets a **page** — a fourth drawer row, `ui/Sync.kt` — over
`quire-core`'s own protocol (HTTP 5878, UDP discovery 5879, the version-4
snapshot, the three-way merge). The shell supplies the two halves the core leaves
out (`sync_export` / `sync_apply_remote`, `rust/src/sync.rs`), the peer book and
the log are the same `settings` rows the other shells use, and the engine is
started **by opening the page** — nothing listens until 同步 has been shown.

The page carries what this protocol actually has: a discovery banner, this
device's address and id, **已配对的设备** with 在线/离线, 上次同步 and 立即同步 /
忘记, **已发现的设备** with 发起配对, the interval presets (10 秒 / 1 分 / 5 分 / 30 分 /
仅手动), 本机别名, and the last dozen log lines. It is the reference app's own page
narrowed to this protocol: that app's 同步 hub also has pairing codes, per-device
statistics, conflict lists, a permission/keep-alive page, D1 cloud sync, cloud
backup and a WiFi-transfer mode, and `quire-core` has none of them.

**The one decision that matters: a library with a database or an attachment
cannot be synced by this build, and it must refuse rather than sync partially.**
This shell's UI does not model either (databases render as a placeholder, images
as an id), and the core exposes no public bulk write for the database layer — so
a snapshot built here would carry `databases: []` / `attachments: []` for a
library that has them. A merge reads *absence* as a deletion: the peer's shadow
would say those rows were agreed present, this device would say they are gone,
and the next merge would delete the user's databases on both machines. So the
gate is checked **before the engine starts** — no threads, no listening socket,
no announcement, the reason on screen — and an inbound snapshot that carries
either is refused. `SyncView.unsyncable` is the reason, and the page draws it.

Why the write path is `replace_all` plus row changes rather than the desktop's
incremental diff: the merged snapshot *is* a whole workspace, and this session
holds a `PersistedState`'s worth of it, so the document half goes back with one
`replace_all` — with `meta` and `settings` read out first and handed straight
back, because that call deletes those two tables and the peer book, this device's
id and the per-peer shadows all live in `settings`. The organizer is *not* part of
a `PersistedState` (a bulk replace leaves it alone on purpose), so its rows go
back as the same `Change`s every organizer write uses, from a row-level diff.
Afterwards the session rebuilds what it holds in memory and **drops both undo
stacks**: their entries name rows the merge may have replaced.

Consequences:

- The engine's jobs are answered on the ordinary one-second tick. The core's
  threads block until the session replies, and the tick is the session's own
  heartbeat, so no second timer exists and an idle app's tick still answers with
  nothing to draw. A job that cannot be answered — an export of a library that
  fails the gate — is answered by **dropping the reply channel**, so the peer's
  pull fails loudly instead of receiving an empty workspace, which its merge
  would read as "this device deleted everything".
- The merge's fresh ids are seeded from `max(local, remote) + 1` per collection
  rather than reserved from the session, and the reload walks every in-memory
  watermark past what it loaded — so nothing minted next can collide.
- `INTERNET` is the only manifest permission (it was already there, reserved for
  this). UDP broadcast reception is not guaranteed on every Android device and
  there is no multicast lock, so discovery is best-effort: a network that filters
  broadcasts leaves 已发现的设备 empty, and there is deliberately no by-hand
  address to fall back on (ADR-0028).
- Not here, and named so they are not mistaken for oversights: the read-only LAN
  **share** (port 5877, `quire-core`'s other LAN module), conflict lists,
  per-device statistics, pairing codes, and the cloud/backup/WiFi-transfer
  siblings the reference app has. The desktop shell's `settings` rows mean a
  library carried between shells keeps its peer book, its identity and its
  shadows.

## ADR-0015 · 收件箱 as home, an instant capture, undo-able deletes, and 引用

Decision: four changes to the organizer, each one a thing the reference app does
and this shell did not.

**收件箱 is home.** The app opens on 收件箱, and the back gesture walks *down* into
it: close the capture overlay, then leave a row's form, then leave the destination
— and both 任务 and the document go **home to 收件箱** rather than out of the app.
Only 收件箱 itself hands the gesture to the system, which is what makes it the
bottom of the stack. The drawer's page tree is therefore the way *into* the
document, and that had to be fixed rather than assumed: `PageTreeRow.onOpen` called
`openPage` and never switched the destination or closed the drawer, so tapping a
page changed what was open behind a 收件箱 that stayed on screen.

**Delete is deferred behind a 撤销 bar.** A delete hides its row the moment it is
asked for and shows a bar with a 撤销 action; the real command goes out only when
the bar's three seconds expire, and 撤销 drops a batch that was never sent. Notes
and tasks both, from the row's ⋯ and from the task detail's 删除任务. The
confirmation dialog is **gone** — the bar is what it was standing in for, and one
fewer tap on every delete is the point. The pending delete lives on the view model
and not in the screen that asked, so the bar survives leaving the page; a second
delete commits the first, so there is only ever one bar.

**Capture is an overlay, not a `ModalBottomSheet`.** Same content — the multi-line
field, the markdown toolbar, the ➤, the tag suggestions — in a plain `Box`: a scrim
that dismisses, a bottom panel, and the caret asked for on the same frame the field
appears.

**A note opens on a page of its own**, with its body, its tags, a 详细信息 sheet and
its replies. And 引用: a comment is an ordinary note carrying `ref_note` — the note
it answers — drawn as a muted `↩ <parent's first line>` under the text and listed
in the parent's 评论 section. `core::organizer` gained the field (quire-core
ADR-0001), the bridge carries it, and every read of it is a projection of the one
catalog: `OrgModel.comments` is `notes.filter { it.ref == id }`, so a comment can
never drift out of the notes list.

Why: the reference app. Its delete hides the row and shows a 3 s 撤销 bar (a
persistent bin is not what it does, and not what was asked for here); its capture
window is a floating panel that is on screen the instant the ＋ is tapped; its
note opens on a separate screen; and its 引用 is a note previewed under the note
that cited it. The overlay is also a straight latency fix: the sheet's spring — a
scrim fade plus a two-stage expand — was what a person experiences as "the
keyboard is slow", because the IME cannot start until the animation lands.

Consequences, including what is deliberately *not* here:

- The 撤销 bar shows the same row for notes and tasks and its three seconds are the
  view model's alone (`SnackbarDuration.Indefinite`, one clock). If the app is
  killed inside the window the delete simply never happens and the row is still
  there — the safe direction, and the reason there is no journal to recover.
- **No persistent 回收站.** It is not a shell feature: it needs soft delete in
  `quire-core` (a column, the store, and the merge), a settings page, and
  restore/purge. The deferred delete is the part that does not, which is why it is
  the part that shipped.
- The overlay loses swipe-to-dismiss; tapping the scrim and the back gesture both
  dismiss it, and the draft survives either. If that reads worse than the latency
  it removes, it is one composable to change back.
- A **dangling ref** is tolerated end to end: deleting a parent leaves its comments
  pointing at an id that names nothing, and the card paints as an ordinary note
  rather than as a broken link — the same rule `blocks.page_ref` keeps. The merge
  remaps a renumbered parent and passes an unresolvable ref through unchanged.
- 详细信息 lists what the core actually holds. The reference's 历史 / 恢复版本 has
  **no counterpart** for a note, so the sheet says so instead of showing an empty
  history.
- The comment is visible to the desktop shell as soon as it reads the same
  `quire.db`; the desktop's projection does not paint the ref yet, which is the
  "ordinary note" answer and therefore incomplete rather than wrong. Its
  `docs/SPEC.md` §四十一 and its own ADR belong to that repository and wait for its
  next core bump.
- Not in this pass, and named so they are not mistaken for oversights: 转为待办,
  multi-select (选择 / 多选), note history, and rolling a completed repeating task
  forward.



Decision: SPEC §四十一's notes and tasks are **two separate pages**, each reached
from its own drawer row, each with its own toolbar and its own state. There is no
tab strip between them and no shared bar. The document is not replaced — leaving
and returning finds it exactly as it was. Inside 任务, the system's back gesture
walks out of a row's form and then out of the page. A stored list's rename /
recolour / delete are behind a **long press on its chip**.

Why: this is what the reference app does. 收件箱 is a page with 搜索 / 排序 / 多选
in its toolbar and a 标签 column; 任务 is another page with 搜索, 新建清单 and its sort
menu, and its own 收集箱 / 今天 / 最近 7 天 chips. They are two screens in the
drawer, not two tabs on one — so a shell that puts one strip over both is a shell
that has to decide, on every control, which half it belongs to. Two destinations
also means the state each one keeps (which view, which list, which needle) cannot
be confused for the other's, and the back gesture has an unambiguous meaning in
each.

The first version of this shell put 笔记 / 任务 chips in one bar over one screen.
That was the wrong shape, and it read as one: a *tab* is a control for switching
between views of the same thing, which these are not.

The long press is the same vocabulary the sidebar uses for a page, and it is here
rather than a chip-adjacent button because a chip row on a phone is already tight.
It closes a real gap: the Slint shells declare `org-list-name-set`,
`org-list-color-set` and `org-list-deleted` and never invoke them, so a list can be
created there and never renamed. The three writes exist in the core and in
`org.rs`; this is the shell that wires them.

Consequences: `NotesBar` and `TasksBar` are separate composables — different
titles, different actions, different menus — and `openNotes()` / `openTasks()`
reset the destination's own state on the way in. 列表/平铺 lives in 任务's overflow
menu rather than the bar: the desktop's copy puts it in the card's header, and on a
phone the bar has no room for it beside 搜索, 排序 and the undo pair (a squeezed
title is the price of trying — it read as "任"). A list's task count in the delete
confirmation is the catalog's own, because the command moves them in the same
undoable step.

## ADR-0014 · A note is one field, and capture is a floating sheet

Decision: a note on this shell is **one blob of text**, created and edited in a
**floating capture sheet** — a bottom sheet carrying a multi-line field, a markdown
toolbar (`#`, `B`, `/`, `•`, `1.`), a ➤ send button and nothing else. There is no
cancel button. The field's `#tokens` become the note's tags, and the core's `title`
field is left empty.

Why: again the reference app. Its capture window is a floating sheet whose bottom
row is exactly that toolbar plus a send glyph, and its note model is a single text
field — `NoteCard` renders the content, then the tags, then the age, with no title
anywhere. A note with a title *and* a body would be this shell inventing a second
model and then showing both on a screen that has room for one.

Three details are load-bearing rather than decorative. `#`, `B` and the two list
keys are text operations with rules that are easy to get *nearly* right (a heading
cycle that eats a list marker, a bold toggle that doubles a mark), so they live in
`MarkdownText` as pure functions with their own unit tests. ➤ is one glyph so the
toolbar has the width. And nothing commits until ➤: the sheet is a draft, and its
text lives in the view model, so a swipe-away loses nothing.

Consequences: the core's `title` stays empty for a note made here, and the
desktop's list shows it as 无标题 above the body's first line. Deriving a title from
the first line would paint that line twice on the desktop — worse than a
placeholder. Notes and tasks are created with **one** command
(`orgAddNote` / `orgQuickAdd`, both carrying the text and its tags), because the
sheet produces one thing and a create-then-fill would leave a blank row on the undo
stack and cost three presses of 撤销 to put away. A note the desktop made with a
title and no body still reads here: the card falls back to the title.

**Not ported from the reference app**: multi-select (选择 / 多选) with its bulk
pin, tag and delete. It is a mode with its own toolbar, its own selection model and
its own undo story, and it is listed in the README's "what does not work yet"
rather than half-built.

## ADR-0012 · The organizer's 今天 is the device's own day, not UTC

Decision: `ui/OrgModel.kt` takes "today" from the device's local calendar
(`Calendar.getInstance()` plus a day offset), not from `now / 86_400`.

Why: the Rust shell's `OrgDates::now` divides unix seconds by 86 400, which is the
**UTC** day. East of Greenwich that is wrong for a large part of every day: at
01:00 in UTC+8 it calls yesterday "today", so a task due today is filed under
近七天 and its badge says yesterday's date. The row's badge and the 今天 filter are
the one place in this app where the user's own clock is the authority — they typed
the date against the calendar on their wall.

Consequences: this is a **deliberate difference from the Rust shell**, not an
accident, and the two shells can disagree about which task is "today" while
standing in the same time zone east or west of UTC. The comparison itself is
unchanged — ISO strings compare as dates because the format is fixed-width. Still
one clock read per redraw (`OrgModel.Dates.now()` is remembered against the
catalog), so the filter and every badge in one frame cannot straddle midnight.
`java.time` is deliberately not used: minSdk is 24 and desugaring is not enabled.

## ADR-0011 · The organizer crosses as a catalog; the document crosses as a view

Decision: the organizer's rows go over the bridge whole — `view::org_catalog`
sends every note, task and list with no filtering, sorting or derived fields — and
`ui/OrgModel.kt` derives the five smart views, the three sorts, the deadline
labels, the chips and the board. The document keeps the opposite shape: `view.rs`
sends rows that are already decided.

Why: the two have different interaction profiles. Every document edit *is* a
command through the core's funnel, so a reply is the natural re-projection point,
and a keystroke is answered with `{"ok":true}` and no rows at all. The organizer's
*filters* — tab, view, list, sort, needle, show-done — are not edits: they are
facts about the window (`UIState` on the desktop, `ADR-0073`'s rule), and sending
each one over the bridge would put a round trip and a full catalog of JSON on
every keystroke of the search box to compute something the shell already has all
of the inputs for. The Rust shell agrees and keeps the same rules in its own
`src/app/state.rs`; no version of `quire-core` knows what 今天 means.

Consequences: the projection rules exist twice in the repository's *family* — once
in Rust for the Slint shells, once in Kotlin here — and a rule changed in one is a
rule changed in the other. The mitigation is the same one the mark offsets have:
`OrgModelTest` asserts the rules that can be wrong without looking wrong (the
week's boundary, the undated-last sort, the inbox fold for a dangling list, a
finished task never being overdue), with the assertions the Rust shell makes.

Every organizer **write** still crosses, and answers with the whole view. That is
not the cheap answer — an edit echoes the catalog back — but it is the correct
one: the row's `edited` instant is stamped on the Rust side, a task may have
changed which views it belongs to, and the chip counts moved. The two fields a
person types into are debounced for 300 ms on the Kotlin side, which is what keeps
that off the keystroke path.

## ADR-0010 · One signing identity, named in the build, used for release and debug alike

Decision: releases are signed with `<USER_HOME>\keystores\debug.keystore` — the
keystore in the user's own directory — and that same key signs debug builds. The
path, alias and passwords are named in `app/build.gradle.kts` as the default
(`keystore.properties`, gitignored, can override them). The keystore *file* stays
outside every repository.

Why: the name `debug.keystore` is Android tooling's default name for a key
generated locally the first time anything was debugged, and it is misleading here
— the user promoted that key to the app's permanent identity, so it is what the
*release* must be signed with. The name describes where the file came from; the
role is the app's signature.

Naming it in the build rather than in a gitignored file is a correction of this
repository's first arrangement. The signing values are the Android tooling's
documented defaults for that key (`androiddebugkey`, password `android`) and are
public knowledge, and the sibling Rust shell already commits them in its
`Cargo.toml`'s `[package.metadata.android.signing.release]`. Hiding them only made
a clean clone unable to publish while protecting nothing.

Extending it to debug builds prevents a specific, silent failure: AGP's default is
to sign debug builds with its own generated `~/.android/debug.keystore`. On this
machine that file happens to hold the same key, so everything looked right — but
the day it is regenerated (a wiped profile, another machine), every `just install`
would put an app on the tablet that the next released APK cannot install over,
and the only fix would be an uninstall, discovered long after the cause.

Consequences: both APKs carry the certificate
`e0bb843a9192a9579727be09083540a277b15bac967d49cf26a8f30d750a6400`, verified with
`apksigner verify --print-certs`, so a debug install and a released install
replace each other freely. v1 (JAR) signing is off — minSdk 24 is exactly where v2
begins — and v2/v3 are on. `scripts/release-publish.ps1` verifies the signature of
the APK it is about to publish instead of trusting the build's exit code, because
a missing keystore yields an *unsigned* release that would otherwise ship.

## ADR-0009 · One version, in gradle.properties, with versionCode derived

Decision: the app's version is written once, as `quire.version` in
`gradle.properties`; `app/build.gradle.kts` derives both `versionName` and
`versionCode` from it, and `scripts/release-publish.ps1` bumps the patch on
every publish.

Why: Android refuses an update whose `versionCode` does not advance, and
Obtainium — which is how this app is delivered to the one device it runs on —
sees an update only when the release carries a new one. Two files to edit for one
release is one file to forget, and the failure mode of forgetting is silent: no
update, no error. The Rust shell derives its version from `Cargo.toml` by the
same reasoning (`cargo-apk` reads `[package].version`); this is that decision in
Gradle's vocabulary, where the single source has to be declared explicitly.

Consequences: `versionCode` is `major*10000 + minor*100 + patch`, so the minor
and patch fields are two digits wide each. `quire.version` must be
`MAJOR.MINOR.PATCH`; the build fails loudly at configuration time otherwise.

## ADR-0008 · Marks are painted from byte offsets, with an identity offset mapping

Decision: a block's inline marks arrive as the byte offsets the core stores, and
are converted to UTF-16 indices in Kotlin (`ui/Marks.kt`) before being applied as
`SpanStyle`s. The visual transformation returns the transformed text with
`OffsetMapping.Identity`.

Why: the two offsets disagree exactly where this app lives. `quire-core` stores
a mark's span in bytes into UTF-8 — that is what the `marks` table round-trips —
while Compose measures text in UTF-16 code units. For ASCII they coincide, which
is how a bug here stays invisible until the first Chinese character: 你 is three
bytes and one unit, so a mark on the third word of a Chinese sentence lands eight
characters early.

The identity mapping is not an approximation but a fact of this transformation:
it adds styling and never inserts or removes a character, so every index means
the same thing before and after. That is what keeps the caret, the selection and
the IME's composing region honest while marks are on screen.

Consequences: mark conversion is a per-block linear walk, run only when the marks
change (`remember(row.marks)`). The conversion has its own unit test, because it
is the one piece of this shell that can be wrong without looking wrong.

## ADR-0007 · The chrome's icons are drawn, not imported

Decision: `material-icons-extended` is not a dependency. The two icons it would
have supplied — undo and redo — are original vector paths in `ui/Icons.kt`;
everything else comes from `material-icons-core`, which Material 3 already
brings.

Why: the extended set is several megabytes of vector paths to ship two glyphs,
in a product whose own specification ranks low RAM above maintainability and
feature count. The Slint shell made the same call for the same reason and draws
its own icons too.

Consequences: a new icon is a few lines of `ImageVector` rather than a
dependency bump. Both icons are stroke-only and unbaked, so `Icon(tint = …)`
colours them with the theme.

## ADR-0006 · Settings live in the drawer, not on the main surface

Decision: the theme switch, the read-only switch for the current page, and
anything global live behind one row at the bottom of the drawer. The main surface
is the document and the page tree.

Why: this is the rule the desktop shell already follows, and a phone is stricter
about it — a control on the main surface costs a row of every screen to serve an
errand nobody runs twice a day. The theme in particular is a global setting that
had no business being a button next to a page's title.

Consequences: `跟随系统` is the default, so the app tracks the device unless the
user says otherwise, which is the platform's own convention.

## ADR-0005 · A separate applicationId, over a shared library

Decision: this app is `dev.quire.compose`; the Rust shell is `dev.quire.android`.
Both open the same database — `files/Quire/quire.db`, the same folder name a
desktop install makes — and read and write the same settings and meta keys.

Why: two application ids, two signatures, two launcher entries, which is what
makes this shell developable without endangering a working app on the only device
it runs on. And one library rather than two because the alternative is a
migration between shells for data both of them already understand: the core
stores pages, blocks, notes and tasks, and neither shell owns any of it.

Consequences: the two shells can hold the same library open in turn, and the
second one to open sees the first one's committed work — but not its uncommitted
work, and not its undo stack. A library is shared between shells the way it is
shared between two devices: at rest.

## ADR-0004 · A block's handle follows selection, never hover

Decision: the block menu's door is a ⋮ that appears in the row's gutter once the
row is focused. A long press opens the menu only on rows that are not text
fields.

Why: a finger cannot hover, so every desktop affordance that appears on hover
needs a selection-driven equivalent — this is the rule the Slint shell learned on
the same hardware. The obvious candidate, a long press, is not available: inside
a text field a long press is how the platform selects text, and a control that
competes with the platform's own gesture loses. So: tap a block, the handle
appears, tap the handle.

Placeholder rows (a table, a database, a picture) are not text fields, so they
keep the long press, which is the gesture touch actually expects for "the rest of
this row's verbs".

Consequences: one 30 dp gutter column carries either the block's marker or the
handle, never both — on a 360 dp screen, two columns of chrome cost more than the
distinction is worth.

## ADR-0003 · A reply carries the whole view — except a keystroke

Decision: every structural request answers with the entire projection (page rows,
the open page's block rows, the flags). The one exception is `setBlockText`,
which answers `{"ok":true}` and nothing else.

Why: full replies mean the UI never patches state in two places, which is the
class of bug that takes a week to find. But a text edit fires on every character,
and echoing a page's worth of rows back per character is work nobody reads — on a
page with ten thousand blocks it is the difference between typing and not typing.
The client already has the text it just sent, so silence is the correct answer
there and only there.

Consequences: the rule is written down in both `session.rs` and `Bridge.kt`,
because it is the one place where a reply's shape depends on the request, and a
future operation that fires per keystroke has to join that list deliberately
rather than by accident.

## ADR-0002 · The page tree lives in the shell, again

Decision: `rust/src/workspace.rs` is a second implementation of the page tree —
title, parent, order, favourite, expanded, icon, locked — with its own create,
rename, delete, subtree and ordering logic. The core's `Command` enum has no page
arms; page writes go straight to storage as `Change`s.

Why: this is not a new decision, it is the existing one arriving here. `quire-core`
owns the document, the database layer and the organizer, and deliberately no page
tree: page operations are the shell's model, which is why the desktop and the Rust
Android shell each carry one already. This repository is the third consumer of the
same rule, not a place to change it — and changing it (moving the tree into the
core) would be a change to the shared crate to suit one shell, in the opposite
direction from where the split was drawn.

Consequences: this version is deliberately smaller than the other two — no bench
pages, no templates, no covers, no search blob. What it does keep is the *format*
of the persisted state, so the three shells agree about the library even though
three copies of the code now decide how to walk it.

## ADR-0001 · JSON over four JNI symbols, not UniFFI and not a symbol per operation

Decision: the Kotlin shell talks to Rust through exactly four exported symbols —
create, open, dispatch, close — and `dispatch` carries one JSON request and
returns one JSON reply. There is no generated binding layer.

Why: the core has no FFI at all (no `uniffi`, no `jni`, no `extern "C"`), because
its rule is that nothing under its `src/` may know about a consumer — so whatever
crosses the boundary is this repository's to invent, and the two obvious
alternatives each cost something real.

*A symbol per operation* puts half the protocol in Rust function signatures and
half in Kotlin ones, and every field, every rename and every new operation
touches both sides and neither compiler sees the other. One string each way keeps
the whole contract in `session.rs`, where it is covered by `cargo test` on the
host, with no emulator and no JVM.

*UniFFI* is the industry answer for this shape and was seriously considered. Two
things ruled it out here. Its Kotlin bindings reach the native side through JNA:
a second marshalling layer, a reflection-based dependency, and a runtime cost
under a UI whose specification ranks low RAM above maintainability and feature
count. And its `#[uniffi::export]` derives would have to go on the shared crate's
model types — the `Block` and `Command` enums — which is exactly the direction the
core's rule forbids.

Consequences: the request and reply shapes are hand-written on both sides, and
the Kotlin half parses with `org.json` rather than a serialization library (flat
payloads, one file, no compiler plugin). A payload that grows beyond what
`org.json` handles pleasantly is the signal to revisit this, not a reason to
pre-decide it. The one operation whose reply shape differs from the others —
`setBlockText`, which answers with nothing — is called out in ADR-0003.

