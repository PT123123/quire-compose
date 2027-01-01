# Changelog

## Unreleased — 子页面块写标题，笔记卡片去描边

### 界面

- **文档里的子页面块直接显示那一页的标题**。以前一个 `page` 块画成「子页面 #12」——要读的人自己记住 12 号是谁。现在块上画的是从抽屉同一份页面表解析出的标题（「高性价比 ›」），点击仍然打开那一页；改了标题，下一帧跟上来。没有标题的页面照抽屉的约定写「无标题」；指向已删除页面的悬空块退回「子页面 #12」，那是它仅剩的真话。
- **笔记的卡片不再描边**。列表卡、详情页的正文盘子、编辑框和评论卡把各自的 1 dp 边删掉，卡片之间靠留白分行，选中/点亮时铺一层圆角底色作为状态反馈——与任务列表同一刀。速记输入框保留它的那条细线：那是输入框和底色的分界，不是卡片边。

## Unreleased — 页面画板：core 共享行 + Compose 画布

### 新增

- **画板页面**。文档页标题下新增「＋ 画板」，或在有画板的页里用「返回画板 / 文档」切换本机的显示；节点是目标页面，不是文本块。节点固定为方形/圆形/菱形（Compose 侧固定 dp，不入库）；节点间关系支持实线/虚线/箭头，拖动节点吸附网格。
- **与桌面同一套数据**。画板、节点、边从 `quire-core` 的 `boards/board_nodes/board_edges` 读取；节点/边用 UUID 标识，按修订合并。`Bridge.kt` 新增 board 操作，`Session::view()` 投影当前页的 board；节点标题由目标页面实时解析，悬停/删除页节点不会丢数据。
- `rust/src/sync.rs` 的导出/导入把三组 board 集合带上快照 v5；旧版 core/shell 会拒绝同步而不是把画板当成已删除。同步更新仍在 core 的协议版本内。

### 验证

- `rust`: `cargo test --lib`（25 项）与 `cargo test --test session_test`（39 项，含画板往返）全绿；`:app:testDebugUnitTest`（含 `BoardModelTest`）全绿；`:app:assembleDebug` 成功，Rust `cargo ndk` 为 arm64-v8a 编入新 bridge，依赖已切到已发布的 `quire-core` `aa64735`。
- 已通过 USB 连着的 OPPO PHZ110 以 `adb install -r` 覆盖安装（保留 `firstInstallTime` 数据），版本仍为 0.6.31。手机实机验证：新页面标题下出现「＋ 画板」，创建空画板 SVG/文字正常；添加「高性价比」和「钱的作用」两节点；选中节点变圆形并连线；点中边后「虚线」变高亮，线确实变为虚线。验收用的「无标题」画板页随后已删除，原 3 个页面仍在。

## Unreleased — 同步：Wi-Fi 上主动拉，自己的旧记录不再当对端

### 修复

- **不再只等电脑推过来**。`ColorOS` 会在应用退到后台几秒后掐掉它的网络，连前台服务也绕不过（实测：服务在跑、通知已授权，切后台约 4 秒后连接仍然超时）；把 Quire 拉回前台，同一个探测立刻就有回应。所以自动同步不再只指望电脑拨进来：在 Wi-Fi 上把兜底轮询从 60 秒改成 10 秒，并且不再只拨「最近还在广播」的对端——只要设备表里有地址、`paired` 且一周内同步过，自动轮询就会拨它。回到前台第一秒还会立刻补拉一轮。
- **不再常驻「局域网同步」通知**。上一版试过挂一个 `dataSync` 前台服务，把进程留在系统不冻结的桶里，让后台轮询继续拨对端；但 Android 要求前台服务必须一直显示一条通知，状态栏里就一直挂着「正在与同一网络里的设备保持同步」，而它还绕不过 ColorOS 对后台网络的限制。现在服务、通知渠道、`POST_NOTIFICATIONS` 请求和 `FOREGROUND_SERVICE*` 权限一起删掉：同步跟随应用的运行，不再为了后台那点不确定的时间换一条常驻通知。
- **同步页那句「后台每 60 秒对账一次」改成实际节奏**：改动后即时推送，Wi-Fi 上每 10 秒对账一次。
- **不再和自己的旧设备记录同步**。设备表里可能留着这台手机自己的记录（旧安装、旧 IP、从自己的二维码读进来的行），自动同步会把这些记录当成对端，一次次连接超时，日志最上面那条失败常常就是它。现在读设备表时会按本机 ID 过滤，启动时还会把已经写进库里的本机记录和过期记录清掉；`sync_note_device` 也拒绝再写入本机 ID。
- **同步失败会直接说是谁拦的**。`connect … os error 10013` 现在会补一句「本机防火墙或安全软件拦住了 Quire 的局域网访问」——这类错误不是对面拒绝连接，而是电脑上的防火墙/安全软件（例如 TinyWall）把 Quire 的直接连接挡了；电脑端 Quire 的日志里会明确写出来。

### 构建

- `quire-core` 跟桌面端一起换到 `c861813`：Windows 入站规则改为「所有网络配置文件 + 仅本地子网」，顺带带来自动同步不再拨号本机记录所需的 `drop_self`。

## Unreleased — 卡片标签即筛选，建议跟着最近用

### 界面

- **卡片上的 #标签现在可以点了**。笔记卡（和任务行）右侧的标签不再是一串死文字：点其中一个，就进入那个标签的筛选——用的是列表上方那排标签芯片同一个入口（`orgPickTag`），筛选栏跟着亮起来。点卡片其余部分还是原来的动词（点亮/打开）。
- **速记的标签建议按最近使用排序**。`#` 一敲出来的候选不再按目录存储顺序，而是按「带着这个标签的笔记/任务里最新修改的那条」排：刚写过的标签排最前，回收站里的不再参与。同分的按名字稳定排序。

## Unreleased — 删页先删后撤，不问要不要删

### 修复

- **删页不再弹确认框**。页面 ⋯ 的「删除」按下即删：抽屉里那一行连同它的子页当场不见，撤销浮条跟着起来，写着「页面已删除」或「页面及其 N 个子页面已删除」。窗口之内点撤销，页面原样回来；不点，那笔写才发出去。撤销不是「把删掉的放回去」，是「一笔从未发生的写」——`quire-core` 没有恢复删页的能力，所以这里用的是 ADR-0015 那套乐观删除（ADR-0039）。
- **正在读的那一页会跟着走**：删掉正在读的那一页，读的人不会继续读一份已经在走的文档。
- **删页时抽屉一起关**：撤销浮条画在抽屉后面的页面上，抽屉挡着就等于没有撤销——看不见的浮条不是一个 offer。
- **最后一份文档留着**：删空了就回不来了——没有回收站，也没有恢复——而桌面端也拒绝这一次删除。

## Unreleased — 速记窗口：先关窗口，再弹「已发送」

### 修复

- **「已发送」的小票现在等速记窗口关上以后才升起**。它原本在 ➤ 按下的那一瞬间就升起来，和窗口一起消失，于是浮在一块正要走的遮罩上、又被还没退场的键盘压着下半截，读的人看到的是「底下露出半块牌子」，而不是「刚才那条笔记进列表了」。现在 ➤ 先关掉速记窗口，键盘随之退场，页面安静下来，小票才在这之后升起（ADR-0038）。等键盘的那一步是有界的（600ms），所以一台不肯退场的键盘只会让小票晚一点出现，不会把它吃掉。

## Unreleased — 笔记详情页：正文有了一块盘子，时间写在页上

### 界面

- **正文不再直接铺在页面底色上**。它落在一块盘子里：列表卡片那层半透明底，加一条按每个主题各自解出来的边（ADR-0036）。标签也在这块盘子里，用一条细分隔线和正文隔开。此前正文用的是页面自己的墨色，读者分不出哪句是笔记、哪句是控件——「＋ 评论」和标签行看起来和正文是同一种东西。
- **修改时间、创建时间、字数、置顶状态写在页面上**，不用再点 ⋯ → 详细信息才看到。创建时间和修改时间一样时只画一行。
- **相对时间（「24 分钟前」）不在页上**：列表卡片已经说过一次，而在这台机子的 1.45 倍系统字号下「修改 2026-11-13 02:14 · 24 分钟前 47 字」超出行宽，尾部会被切成「24 分…」。
- **详情页顶栏是 ← / 编辑 / ⋯**。⋯ 里只有「置顶」和「详细信息」，置顶那条的文案随状态翻转（置顶 ↔ 取消置顶）；页面上原来那颗置顶按钮没有了。
- **评论卡、列表卡、编辑框和正文盘子用同一条边**，阅读态与编辑态的几何一致，切换时页面不重排。

### 修复

- **详情页能改正文了**，推翻「笔记详情页改为只读」那一轮。编辑是这块盘子的一个模式：点 编辑 起一个和正文同形状的输入框，取消 丢弃草稿，完成 一次写入——和别的写一样，一条撤销浮条能退回去。返回手势先退出编辑态再退出笔记，打了半句不会被一次返回吃掉。
- **置顶与取消置顶会刷新修改时间**，页面上的时间因此会跟着动。这是原有行为，这轮只是把它写在了脸上。

## Unreleased — 同步改为实时推送:改动即到,间隔档位退场

### 界面

- **设置里的同步档位收成两个模式:「实时」与「仅手动」**。10 秒 / 1 分 / 5 分 / 30 分的定时器模型退场——它描述的节奏已不存在;实时模式下状态行说「改动后即时推送 · 后台每 60 秒对账一次」。

### 修复

- **内容改动现在即时推送**:最后一击 1 秒后(原 2 秒)发起同步轮,连击打字自动合并;对端在 1~3 秒内收到。每一击都会刷新计时,所以 1 秒就是打字防抖。
- **写触发的同步改为推-only**(core 0b081f0):只把自己的快照推给对端(对端合并并应答一致态,本端收下)——省掉拉取对端全库的半程,每次推送的合并成本减半。60 秒对账轮保持全量,负责拉取对端的改动。
- **每 60 秒一次后台对账轮兜底**,覆盖推送错过的情况:对端当时被冻结、失败冷却中的设备、无人察觉的漂移。旧的「同步间隔」设置不再驱动任何东西。
- **设备一上线立刻对账**:平板唤醒、桌面重开的那一刻,这方欠它的推送马上补上,不等下一个对账分钟。
- **info 探测 3 秒读超时**(core 3c434c2):被系统冻结的对端内核仍会完成 TCP 握手,原来 30 秒读超时会拖住串行 worker——现在 3 秒出局,失败设备 60 秒冷却,实时推送不再被冻结对端卡死。

## Unreleased — 局域网发现重新上膛:听见的每一拍都有回话

### 修复

- **两台设备在同一 Wi-Fi 下互相听不见了的问题,从根上修**。此前发现只有两路瞎广播——每台设备只在自己的广播被**对方**收到时才可见;而安卓 Wi-Fi 驱动默认按进程过滤入站广播/组播,一台设备的广播落空,两台就永远互相沉默。现在三层兜底:
  - **应用启动即持有 MulticastLock**(`CHANGE_WIFI_MULTICAST_STATE` 权限):同步监听器真正开始收到局域网上的拍子,这是 LocalSend 一类应用能秒级互相看见的前提。
  - **听见的每一拍都会应答**:向对方的 HTTP 服务单播一个 `/sync/hello`(TCP 单播是任何驱动都不过滤的通道),对方记录本机并回自己的名片——**任意方向的一个包落地,双方就互相持有**。应答不触发应答,不会成环;每台设备每 20 秒最多一次。
  - **拍子本身走双路**:广播之外再发一份到组播组 224.0.0.178(`/24` 段是部分安卓设备唯一接受的组播范围,LocalSend 协议记录了同一教训)。
- **「刷新」不再被 60 秒在线窗口拦住**。窗口只是自动同步的保守规则;手动刷新现在拨号设备簿里**每一个有地址的设备**——广播被滤的设备地址还是好的,只是 `last_seen` 陈旧,刷新一句「暂时没有发现可同步的设备」才是任何发现层修复都够不着的那种失败。真离线的设备代价是 worker 里一次超时。
- **刷新不再被幽灵行拖住几分钟**。设备簿里同一台桌面会留好几代行(每次重装一个新 id,同一个地址);刷新按地址去重——每个地址只拨最新的一行、**还活着的设备排最前**,真设备秒级到位,死地址排在队尾慢慢磨;info 握手对沉默地址 2 秒即放弃(原来 5 秒)。真机日志曾拍到:与平板 8 轮成功后,一墙的逐行 connection timeout 从 02:52 磨到 02:53。
- 桌面端(quire-desktop)同一 pin 同一规则;旧版本设备与新版本互通不受影响。

## Unreleased — 任务的「移动到」收成一扇门

### 界面

- **任务 ⋯ 菜单不再为每个清单列一行「移到【xx】」**。菜单里只剩一条「移动到…」，点开才是第二层：一行一个目的地，收集箱第一、其余按自己的次序，每个清单带着它自己的颜色点。
- **任务现在所在的清单会打勾**，而不是被跳过——一个挑选目的地的地方，「我已经在哪儿」和「我能去哪儿」是同一个列表里的两个问题。

## Unreleased — 笔记详情页改为只读

### 界面

- **笔记详情正文现在是可选择的阅读文本**，不再进入编辑框或在详情页提交正文修改；置顶、评论等独立操作仍保留。

## 0.6.20 — 无变化的同步不再重绘笔记页

### 修复

- **收到相同快照时不再重绘整个工作区**。只有合并真的改变页面、块、笔记或任务时，才刷新当前视图；同步成功记录仍会保存在同步页。
- **失败设备不会每个同步周期都重试**。自动同步失败后冷却 60 秒；手动点击“立即同步”仍可马上重试。一个同步批次会等所有目标结束后再启动下一批，避免超时目标让队列不断堆积。

## 0.6.19 — 设备广播不再触发整页刷新

### 修复

- **局域网设备的重复广播只更新在线时间，不再每 4 秒重绘整个工作区**。新设备出现、地址变化、设备重新上线或离线时仍会刷新设备状态。

## 0.6.18 — 局域网同步绕过 VPN 路由，后台也能响应

### 修复

- **VPN 默认路由不再截走手机间的局域网连接**。同步套接字绑定到物理 Wi-Fi，设备发现和笔记传输走同一局域网。
- **Quire 退到后台后仍会处理同步请求**。后台以较低频率泵送同步队列，避免对端的快照请求一直等待。

## 0.6.17 — 同步失败不再提前确认合并基线

### 修复

- **对端没有成功接收回推时，不再把本地合并结果记作双方已同步**。此前本地已经应用合并，
  但回推失败也会提前写入 peer shadow；下一轮可能因此把对端尚未拥有的笔记误读为删除。
  现在主动同步只在收到对端成功响应后提交 shadow，失败则保留旧基线。

## Unreleased — 下拉刷新不再罗列离线设备

### 修复

- **下拉刷新时不再把设备簿里的离线设备逐个显示成错误**。设备暂时没广播是正常状态，
  刷新只连接当前在线的设备；没有可连接设备时安静结束，真正的连接失败仍保留在同步记录里。

## Unreleased — 文档页不再闪退，侧边栏的「页面」叫「文档」

### 修复

- **打开任何文档都会闪退**（笔记和任务正常）。
  `ArrayIndexOutOfBoundsException: length=0; index=-5`，栈在
  `SlotTableKt.key` → `SubcomposeLayout` → `LazyListMeasuredItemProvider` ——
  **Compose 的 slot table 被读越界了**，崩在 LazyColumn 的测量阶段，
  所以是整个页死掉而不是某一行画错
- **这不是页面的数据结构不对，是 key 会撞。** `LazyColumn` 用 key 寻址它的
  slot table，而文档页原来直接拿 `blocks.id` 当 key。core 的 `blocks.id` 是
  PRIMARY KEY，**本不该重复** —— 但这份库是从一次合并里回来的，合并时
  两边各自铸了同一个 id、renumber 漏掉之后就会重复，而 `items(key=)`
  遇到重复不是画错一行，是读出界、崩掉
- **修法：key 由 `blockRowKeys()` 统一分配。** id 唯一时就是 `b<id>`（便宜且
  稳定，重排时能复用），重复时才退化成 `b<id>@<深度>` 再加计数器兜底 ——
  也就是「核心该报的错」不该由界面替它用闪退来说
- **侧边栏的页面树同样的隐患一并修掉**：它的 key 是 `page-<id>`，同样会在 id
  重复时读越界，现在带上了位置

### 界面

- **侧边栏的「页面」改成「文档」**（页面树那一节的分组标题）

## Unreleased — 快速滑动不再卡，滑到顶部不再自己刷新

### 修复

- **快速滑动笔记列表时会停顿一下**。`orgNoteLit`（哪一行被点亮）本来是那 62 行
  列表 `remember` 的 key之一，所以**每点一下卡片，整份列表都被重新过滤、重新排序、
  重新映射一遍** —— 就发生在点击落下的那一帧。快速划过去时，每经过一个被点过的
  行就撞上一次；一次 fling 穿过好几个被点亮的行就撞好几次。「点亮」是一个**绘制
  事实**，不该参与整份列表的推导，所以它被摘出数据层，改由卡片自己带一个
  `lit` 参数在绘制时读：现在一次点击只重画那两张答案变了的卡片
- **滑到最上面会震动一下（自己触发刷新）**。下拉刷新的顶部判定写的是
  `firstVisibleItemScrollOffset > 0` 就认为「不在顶部」，而这个值是**已经被滚过去
  的那一点点**（一行还差几个像素没对齐，是 fling 停下的正常位置，不是边界）。
  于是快速上滑停差几个像素的地方，下一次向下的手势就被当成了越界滚动 ——
  手臂那几像素的错位读起来就是「顿一下」，而越过阈值就成了一次没人要的新鲜事
  （震动 + 转圈）。现在「在顶部」给 8dp 的容差：早几个像素能拉，不影响任何人
  能感觉到的���势，而它决定了刷新是被**请求**的，还是**自己发生的**

- **修正刷新回收手势的 delta 方向**。Compose 的 `onPreScroll` 中，列表内容向上
  移动时 delta 为负；已有偏移应在这个方向被扣减。之前代码消费正值，方向与
  `onPostScroll` 的拉出方向不对称。现在改为消费负值并按实际回收距离扣减偏移。
  这是代码层面的修正；抖动和动画异常是否完全由此造成，仍需在手机上确认

- **快速下滑先顿约 200ms 才开始 fling**。嵌套滚动里，子列表在放飞自己之前要先
  等祖先的 `onPreFling` 返回，所以这个回调里做的**任何**事都直接垫在每次 fling
  的开头。下拉刷新的 `onPreFling` 无条件先跑一遍
  `animate(offset, 0f, tween(200))`，而普通 fling 时 `offset` 是 0 ——
  `animate` 没有「已经到位就直接返回」的快速路径，`0f → 0f` 的空动画也要**跑满
  整个 tween 的时长**（逐帧确认过 1.6.8 的字节码：循环按 duration 收尾，不看起
  止值是否相等）。于是列表原地冻 200ms，然后才以全速滑走 —— 正是「顿一下才加
  速」。慢拖不触发 fling 所以无感，笔记和任务两页都裹着同一个组件，所以两页都
  顿。现在没有任何偏移时立刻返回、一帧不占；只有真的拉出了偏移，才走原来的回
  弹 / 进驻动画

## Unreleased — 笔记卡片与它的弹出菜单

### 界面

- **笔记的弹出选项面板有了一圈细边界**。`colors.surface` 画在一页
  `colors.background` 上，两者太接近，面板读起来像「换了个色调」而不是
  「一个带边的东西」—— 于是用主题自己的 `border` 沿顶边画一根发丝线，
  配上 sheet 自己的圆角。线宽固定 1dp，不随字体缩放变粗
- **弹出的选项里不再显示正文**。它原来把笔记首行顶在最上面当作标题 ——
  但那正是笔记本身，而这块面板是为了「做点别的」才打开的；屏幕上唯一没有
  余地浪费的地方，不该先复述一遍你已经有了的东西
- **菜单精简到四项，顺序是「复制内容、置顶、转为待办、删除」**。去掉的是
  「详情」「详细信息」「评论」「复制唯一 ID」，每一项都是**另有自己的门**而不是
  被挤掉的：详情变成卡片的第二次点击（见下），复制唯一 ID 本来就是「复制内容」
  交付内容里的一行，评论在笔记自己的页面上、回复就摆在那里
- **「复制内容」排第一，「置顶」排第二**。复制是唯一没有其他入口的动词；置顶在
  详情页也有，但要先打开笔记，而在列表上这个动词多半就是你来的目的
- **笔记卡片再点一次进入详情**。第一次点击点亮这一行，第二次点同一行才打开；
  点**别的**行只是移动光标，不会打开任何东西 —— 这样在长列表里划一遍不会变成
  一堆没人要的页面
- **详情页的置顶不再是一颗星星**。菜单里的置顶已经移走，页面上这个按钮成了唯一
  的入口，而五角星在任何一个别的 app 里都读作「收藏」，那是一件完全不同、
  且这个库里并不存在的事。现在它是一个写着「置顶」/「取消置顶」的按键
- **「收件箱」改名为「笔记」**（侧边栏那一行与页面标题）。代码注释里的
  「收件箱」保持不变 —— 那是代码内部的指代，不显示给用户

## Unreleased — 同步不再把「对方是空的」读成「你删光了」

### 修复

- **一次同步清空了一台设备的整个库（数据丢失，最严重）**。两台安卓设备在同一个网络上，
  其中一台刚装五分钟、什么都没有；第一轮同步之后，有内容的那台变成空的 ——
  10 个页面、62 条笔记、9 个任务归零，界面上收件箱和任务都是空的。
  数据从自动备份 `bak2` 完整恢复
- **根因**：`merge.rs` 的 `decide()` 在**没有 shadow**（两个设备从未达成一致）时，
  把「本地有、远端没有」判成 `Pick::Remote`，而 `merge_flat` 里 `Pick::Remote` 遇
  远端不存在时的语义是**删除**。三方合并的前提是三方都有，第三方缺席时
  「对方没有」既可能是真删了、也可能是**对方从没见过这一行**，代码选了前者。
  新手机的空快照于是被读成了「对方删掉了一切」，一次合并清空了整个库；
  合并结果又被存成 shadow，「空」从此成了两边的共识，数据再也回不来
- **闸门只长在 push 方向**。「从未在网络上广播过 — 已拒绝」只对广播发现的新设备生效，
  而新手机一旦进了设备表成为已配对设备就放行了 —— 危险的删除发生在 **pull** 方向，
  那里没有设防
- **修法一（`decide()`）**：没有 shadow 时远端缺失一律**保留本地**。
  误判成删除不可恢复，漏判只晚一轮。shadow 真正见过的那一行才算删除的证据，
  所以**用户真的删掉的东西仍然会同步过来**
- **修法二（`sync_apply_remote`）**：**整轮拒绝空快照**。判据是「空是一个整体」——
  用户可以没有任务、可以收件箱为空，但不会五类同时为空而本机还有数据。
  本机为空不是拒绝的理由，那是普通的首次同步。拒绝会写进同步日志并说明
  「这一轮没有动本机的任何数据」
- **没有做成「移入回收站」**。回收站解决的是「用户明确删了」，
  不是「协议读错了缺席」—— 把误判的合并塞进回收站，用不了一周回收站就全是
  用户从没删过的重复项。**误判的删除应当被阻止，而不是被记录**
- 五个测试钉住这件事：`no_shadow_never_reads_a_missing_remote_row_as_a_deletion`、
  `an_empty_snapshot_from_a_peer_cannot_empty_this_device`（端到端：真建两个页面写一段
  文字，再让空设备来一轮，然后断言它们还在），以及三个守住没修坏的地方 ——
  新手入的库仍能同步进来、shadow 见过的删除仍然是删除、有数据的对端不会被误判为空。
  详见 `quire-core` 的 ADR-0129

## Unreleased — 扫码与二维码传数据，侧边栏亮出版本号

### 同步

- **二维码传输: 出码 / 扫码，两台设备在广播不通的网络上也能对上**。设备列表靠 UDP 广播填，
  而广播没有任何 manifest 权限能保证到达 —— 访客 Wi-Fi、AP 开了客户端隔离、或者网络直接把
  那个端口丢了，那一栏就永远是空的，页面自己写的「打开另一台设备就会自动同步」也就成了它
  兑现不了的承诺。现在同步页多了一节「二维码传输」：一边**出示二维码**（码里是
  `{v,t,id,name,addr,url}`，底下把地址用字写一遍，摄像头对不上焦时还能照着输），一边**扫码接收**。
  码里带的是**门，不是数据** —— 一份工作区远超二维码的容量（版本 40 也就 2953 字节），照片式
  传输要另维护一套协议；而这一节的形状与 ActivityWatch 的 WiFi 传输完全一致（它的码带 SSID 和
  后面的地址，字节走 HTTP），这也是它值得抄的原因：连不上广播的网络，仍然可以被拨号
- **扫码那一侧跑的是引擎现成的一轮，不是新的传输**。`syncQrPull` 把码里的字段变成一条设备表
  的记录（`sync_note_device`，广播发现走的是同一个调用），然后交给 `Cmd::SyncWith`：拉快照、
  合并、把合并后的结果推回去。于是对端认出「这就是刚扫的那台」，日志、shadow、拒绝一个 id
  对不上的快照，全是每一台设备每天都在跑的那条路。两个方向也是**一个来回**，不是两次传输 ——
  扫一次两边就收敛
- **相机权限在按「扫码接收」时才要**，不在冷启动时要。冷启动弹权限是用户还没有上下文的问题；
  拒绝也不是死路：对方页面上码下方就写着地址。相机在清单里是 `required="false"`，没有摄像头的
  设备照装不误
- **扫码页沿用 AW 的 `AwCaptureActivity`**，因为要解决的是库的默认值而不是偏好：
  `focusMode = AUTO` 是一次性对焦，库里的 `AutoFocusManager` 只在 `onAutoFocus` 回调里清标志，
  丢一次回调（现代 ROM 驱动 legacy Camera1 不罕见）标志就永久卡住，预览一直糊。所以改成
  连续对焦（HAL 自己维持，不依赖回调链），再叠一层点按对焦（临时切 AUTO、设区域、
  `autoFocus()`、回调或超时切回 —— Camera1 在连续模式下忽略 `setFocusAreas`）

### 界面

- **侧边栏底部的「设置」那一行右边亮出 `v<versionName>`**。放在这行而不是设置面板里：一个 bug
  报告的第一句通常是「哪个版本」，而答案已经在屏幕上，不用翻一层 sheet 再滚一段。读的是
  `PackageManager` 而不是生成进 `BuildConfig` 的常量 —— 亮出来的意义就在于它是**装在机上的**那个
- **新建笔记的输入框有了一条浅浅的边界**。它的面板本来就是 `colors.background`，所以裸的输入框
  和它所在的面板是同一个颜色，没有任何东西可以指。现在是主题自己的 `border` 一根发丝线
  （底下垫一层 `colors.card`），和参考应用画 composer 是同一条规则 —— 一条新笔记看起来是
  「写进了某个东西里」，而不是写进了背景里

## Unreleased — 下拉刷新带着列表走，转圈等这一轮跑完

### 下拉刷新

- **整条列表跟着手指下来**。以前被拉开的只有指示器, 首行纹丝不动, 手势读起来就是
  「没反应」; 现在 `content` 整体下移, 顶部让出的那道缝就是拉动本身, 指示器站在缝
  里而不是压在首行底下。偏移在布局 lambda 里读, 拖动的每帧只重画、不重组
- **手势不再被 `busy` 拦着**. 后台同步计时器也会置 busy, 只能在两轮之间才拉得动的
  刷新看起来就是坏了。改成下拉自己"扣住"转圈, 一直等到 busy 落下; 下有底 (这一拉
  压根没起轮的场合, 转圈不能一闪而过) 上有顶 (一轮永不回答, 也不能把列表永远按住)
- **箭头跟手旋转、渐显, 过了阈值变强调色** —— 离手之前就说清这一拉会不会成。依旧
  是手写的 `NestedScrollConnection`, 零新依赖: material3 的 `PullToRefreshBox` 要
  material3 1.3, 为一个手势在每块屏幕底下 bump BOM 不值

## Unreleased — 同步自己上屏，发完的笔记自己到位

### 同步

- **对端的更改自动出现在屏幕上**。自动同步其实一直在跑(ADR-0032),但壳里的 writer
  时钟把每秒 tick 的回答**扔掉了**——引擎答完一轮同步会带回整个视图,壳不接,屏幕
  就永远停在上一帧:电脑上改的东西其实已经在手机库里了,却要一次下拉刷新或一次
  页面切换才肯露面。现在 tick 的回答照常应用,和任何别的桥调用同一条路
- **回到前台立刻补拉一轮**。锁屏和切走的那段时间 Android 停掉时钟,积攒的更改原来
  要等下一个 10 秒窗口;现在回到前台第一秒就要——这一下走的还是 `syncTransport`,
  所以它也被「库还没打开」这道门挡着,`onStart` 抢在库前面也不会扑空
- **写完 2 秒就推**。内容一落笔(块、笔记、任务、撤销、页面的增删改名)就记下时刻,
  自动计时器看见它就提前开一轮,不再干等窗口到期;连续击键各自刷新时刻,所以这
  同时也是打字去抖——手停了 2 秒,轮才走。导航的副作用(最近打开、分支折叠)不碰
  这个标记,一次点开页面不值得一轮同步

### 收件箱

- **发送完的笔记,列表滚到它、点亮它**。以前发送 sheet 一收,新行落在哪儿全看列表
  当时站的位置;现在发送用差集找出刚长出来的那一行,列表滚过去,点亮的还是它
  (ADR-0031 的点亮语义)。被当前筛选排除的行没有可滚去的座位,那就是筛选的诚实
  答案,而不是一次失败的跳转

### 界面

- **侧边栏的收件箱、任务、同步有了选中高亮**。这三个入口原来根本没有选中态,点到
  哪里侧边栏都一个样;现在亮着你站的地方,和页面树同一套视觉。顺带修了同一类
  谎话:进了收件箱,页面树里上次那个页面还亮着——现在只有文档页亮页面行
- **文档页顶栏的「撤销」「重做」也拿掉了**。收件箱和任务顶栏收起这一对的时候
  (ADR-0033)文档页的还留着,是当时给正文留的唯一入口;现在一并收掉,两个壳的
  顶栏说同一句话,按钮背后那套桥调用也一并清了

## Unreleased — 顶栏收起来两个按钮,任务的一勾有了浮条

### 收件箱 / 任务

- **两条顶栏不再有「撤销」和「重做」** (ADR-0033)。`OrgBar` 原来在标题旁边画五枚
  按钮,标题还得给自己留一个最小宽度才不被挤成「任」;现在三枚。理由不是省地方:
  工具栏上那枚灰箭头答的是「某个上一步,大概」,而浮条答的是你刚做的那一次点击——
  「任务已完成 / 撤销」。文档页(编辑器)的那一对当时留着,后来在下一轮里也收掉了
  ——顶栏不给撤销是同一个决定,不分页面
- **代价说清楚**:顶栏这一对以前是没有键盘时唯一能回退「笔记正文改错 / 截止日期挪错」
  的入口,现在触屏上没有了。浮条只覆盖它叫得出名字的写(删除、转为待办、完成),
  核心那边的分区撤销栈在这个壳里暂时摸不到
- **任务点完成后会弹撤销浮条** (ADR-0033)。行上的方框、详情页的、⋯ 菜单的、还有
  多选的「完成」都算。它和删除的浮条**不是同一套机制**:删除是「先藏起来,窗口到点才
  真发」,撤销是把那次写丢掉;勾选不能这么办——行得先动一下这次点击才算数,而行的
  状态不能同时有两个答案。所以勾选是**立刻写**,撤销再反向写一次,多选的那条浮条因此
  握着一整批 id 而不是一个
- **一根浮条只给最新的那次操作** (ADR-0033)。删除和勾选的窗口以前各数各的时钟,现在
  共用一个单调的 token,「谁在屏幕上」由 token 大小决定。两条独立的效果各自
  `dismiss` 会顺手把对方那条也擦掉——然后删除会在没人看见的 3 秒后真的发出去
- 两个窗口长度不同是有意的:删除的 3 秒是**截止**(到点行就真没了),勾选的 5 秒到点
  什么都不发生,所以它可以长一点,给手指读完浮条再点到「撤销」两个字的时间
- 笔记 ⋯ 的「打开」改叫**「详情」**,任务 ⋯ 的「打开详情」也叫**「详情」**——同一扇门
  在两个菜单里用同一个字。「详细信息」不变,它仍然是编号和日期那张浮层,两个词不是一回事
- 已装的是 0.6.6,ADR-0031 那一轮还在树里:所以「单击卡片就整页跳走」和「在详情页按
  返回结果是退回桌面」这两条其实已经改好了(单击只点亮这一行,进页面走 ⋯;返回手势
  的处理链里加了「关掉笔记页」这一支)。这一轮确认它们在新包里成立,没有重做

## Unreleased — 打开应用就在同步，Wi-Fi 下是最激进的节奏

### 同步

- **进入应用就自动开始同步，不用先去同步设置** (ADR-0032)。以前引擎是「打开 同步
  页面」才启动的,一台从来没去过那个页面的手机根本不在局域网里——新加的
  `syncOpen` 由启动流程直接发出,页面自己的 `syncState` 现在只是刷新和 pump。
  网络监听听的是**默认路由**(不是「有没有 Wi-Fi 硬件」):手机可以连着已保存的
  Wi-Fi 而默认走蜂窝,那时候去问硬件就是在用流量每十秒拨一次局域网
- **在 Wi-Fi 下采用最激进的同步节奏：每 10 秒**,和桌面端同一个数字,所以在家里
  的局域网上两端已经看不出差别。离开 Wi-Fi 时按你选的间隔走,不给默认间隔发明的
  数字——移动数据正是这个策略要躲开的
- **覆盖是单向的**：Wi-Fi 下选「30 分」也拦不住 10 秒(局域网上一轮只有几毫秒,让
  设置压住传输方式是本末倒置),但选得比 10 秒更快的仍然照旧——规则管上限,不管下限。
  两个方向都有测试钉住
- **刚连上 Wi-Fi 就立刻同步一轮**,不然装上了激进的节奏还要把已经开始的 60 秒窗口
  等完——那正是这个节奏要消掉的那种等待
- **10 秒 那个档位以前是假的**：`MIN_INTERVAL` 是 15,所以选了「10 秒」存下来的是
  15。桌面端有同一个毛病(两个钳位一个 10 一个 15),两边都修了,也都补了测试
- 同步页现在会显示**实际在跑的间隔**和当前是不是 Wi-Fi:一颗写着「30 分」的按钮压
  在一个 10 秒的计时器上,不说清楚就是页面自己打自己的嘴
- 新增 `ACCESS_NETWORK_STATE` 权限(普通权限,不弹框):`ConnectivityManager`
  没有它答不了「当前走的哪条链路」

## Unreleased — 单击只选中、菜单的两个词、设置可复制（桌面 ADR-0135…0138 的这一半）

### 收件箱

- **点笔记卡片只点亮，不再打开笔记页** (ADR-0031，桌面端 ADR-0137)。以前每点一张
  卡片，列表就被整页盖掉一次——读一条列表要进出五趟。现在**点一下 = 选中这一行**，
  笔记页从卡片的 ⋯ 菜单进：「打开」，或者「详细信息」——后者打开时详细信息浮层已经
  展开。「打开的笔记」和「点亮的笔记」在视图模型里是**两个值**（`orgNoteSel` /
  `orgNoteLit`），所以一次点击没有任何路径能顶掉你正在读的列表
- **⋯ 菜单新增「详细信息」**——以前它只躲在笔记页自己的 ⋯ 里，压在最长能有八张
  卡片高的正文下面，问一条笔记的编号和日期得先翻过正文
- **⋯ 菜单新增「复制唯一 ID」**——同步和 指令 靠它认行；「复制内容」带的是整段，
  这是把那行 ID 单独剪出来
- 打开卡片菜单会把高亮挪到那张卡上：菜单里的每个动词都作用在它为之打开的那一行，
  亮着的行就是「哪一行」的答案
- **返回手势现在会关掉笔记页**——以前在笔记页上按返回是退出应用；点开路径挪进菜单
  之后，这个缺口就变成了「两次手势的往返」和「丢掉整个应用」的差别
- 回收站里的行同样点选点亮：回收站是同一张列表翻了个面，指向其中一行是同一个问题
- 任务那半边一行没动（桌面端也没动）：任务行的点击本来就是打开

### 设置

- **「关于」里的文字可以长按选中复制了** (ADR-0031，桌面端 ADR-0135)，并且补上了
  从来没有过的**版本号**一行——报 bug 最需要的那串字符，以前只能干看着

## Unreleased — 局域网内自动同步、下拉刷新，以及把「配对」整个去掉

### 配对没有了

- **打开同一网络上的第二台设备,两台自己就开始同步。** 收到广播的设备就是会同步的
  设备,不需要任何操作:同步页的两组列表(已配对的设备 / 已发现的设备)合成一个
  「本网络上的设备」,每行只有一枚「立即同步」,排序也改成**在线优先**——以前按
  配对排,现在配对没有了,那会把真正在线的设备排在第二位(ADR-0030,桌面端
  ADR-0128)。**没广播过的地址推来的快照仍然拒绝**——这是唯一还留着的区分
- 为什么这么做不花代价,值得记下来:广播本身就是明文 JSON
  `{"id":…,"name":…,"kind":…,"port":…}`,每 4 秒发一次,收到就写进设备表。所以
  「配对」从来不是一张凭证,只是把同一个问题问了第二遍。安全边界从「一个会自报
  身份的进程」变成「任何能连到 5878 的东西」——家里的或办公室的局域网上,这正是
  已经信任的那批设备
- **升级路径**:旧版本写下的设备表里可能有 `paired: false` 的行(广播到过但没配过
  对的设备)。现在没有代码会改写这个标记了,所以去掉过滤是必须的,否则那些设备会
  永远看不见。测试 `every_device_in_the_peer_book_is_a_rounds_candidate` 钉住这一条

### 下拉刷新

- **收件箱和任务都能下拉刷新**,包住各自的 `LazyColumn`,用的是
  `NestedScrollConnection`——约 60 行,**没有加任何依赖**。Material 3 自带的
  `PullToRefreshBox` 才是标准做法,但它在 material3 1.3 才有的,这个工程停在
  compose-bom 2024.06.00,为了一个手势去动整个 app 的 BOM 不划算。它守住的三条:
  只在**列表顶部**才拉(过了第 0 行就把每一个 delta 原样还回去,所以向上滑仍是列表
  自己的 fling)、拖动有阻尼有上限、一轮同步进行中拉不动(下拉的指示和顶栏的
  刷新是同一件事的两个表面)。**看板没有加**——它的列是横向滚的,竖向下拉是另一个
  手势、另一个意思

### 界面上

- **「全部笔记」不再刺眼。** 选中的 chip 原本是 22% 强调色的蓝底(而且它默认就是
  选中状态),现在是中性的一层抬起表面加普通边框,和桌面端同一刀(`OrgChip` /
  `OrgFilterChip`)

### 修复

- **core 加了 `busy_timeout`**(core ADR-0005)。电脑端报过的「未能把写入的更改落盘」
  不是安卓的锅——是**接收方自己**在推快照时 flush 写队列,和它自己的后台写入撞了,
  而没有 `busy_timeout` 时撞上就是**立刻失败**而不是排队等。现在等 5 秒
  (SQLite 对 busy handler 的默认建议值),真被锁住仍然失败——那才是该失败的情况

## Unreleased — 收件箱与任务的「刷新」，一次跟所有设备同步

### 「刷新」= 一次跟每台已配对设备的同步

- **收件箱 and 任务 both carry a `Refresh` icon that starts one round with every
  paired device, right now** (ADR-0029). It is a sync round, not a reload of the
  local list — a list that is correct but missing a note from another device looks
  identical to one that was never refreshed, and the round is the only thing that
  makes it complete. It goes with *every* device rather than a named one: the press
  means 「我的笔记不在这里」, and which device has it is not a question asked at that
  moment. Drawn only when a paired device exists
- Which devices one round dials is now one function
  (`Session::peers_due_for_a_round`), shared with the auto-sync timer, so a
  hand-started round and a background one cannot disagree about who is reachable.
  A paired device that is not currently on the network is **named in the status
  line as skipped** rather than silently dropped
- The icon turns into a spinner while a round is in flight, matching the 同步
  page's own bar — 「正在同步」 looks the same in both places
- A round that lands re-projects 收件箱 and 任务 as it always did: this shell's
  `sync_pump` already rebuilds the whole catalog into every `Outcome::Full`
  reply, so the desktop's missing `org_refresh` had no counterpart to fix here
  (desktop ADR-0127 records that half)

## Unreleased — 平板联调：push 的身份、以及去掉「按地址添加」

Two things a real two-device round found (ADR-0027, ADR-0028).

### push 快照现在写明是本机推的

- **A round against a desktop no longer ends in `push answered 409`.** The merged
  snapshot this shell answers with — which is also what it *pushes* — kept the
  identity of whoever sent it to us (`merge` carries the remote's `device_id`
  forward), so the desktop was told it had pushed to *itself*, did not find that id
  in its own peer book, and refused with 409. The data converged anyway (the pull
  half had landed, and the desktop's own rounds pull), so the cost was the round's
  report and the scary line on the 同步 page — which is exactly why it took two
  real devices to find. Found by pairing a real tablet with a desktop on the same
  LAN; the unit tests drive `sync_apply_remote` and never look at the identity it
  returns

### 去掉「按地址添加」

- **Devices are found on the LAN; there is no field to type an address into.** The
  按地址添加 row and its 配对 button are gone, and `Cmd::ProbeAdd` is gone from
  `quire-core`. A device appears in 已发现的设备 because its announcement was heard
  and is paired from that row. The row existed because broadcast reception is not
  guaranteed on Android (no multicast lock), which made "discovery heard nothing" a
  state the user could work around instead of one worth fixing — and it asked for
  the address of a device the user is holding. A network that filters broadcasts now
  leaves the list empty, which is the honest answer; bringing the door back is a row
  and a command if it ever matters

## Unreleased — 笔记与任务按 唯一 ID 合并，revision 说了算

The organizer's half of the sync, ported to the reference app's rule (core ADR-0004,
this shell's ADR-0026, the desktop's ADR-0125). `notes` and `tasks` now merge by their
**唯一 ID** and settle two copies of one row by the newer **revision**; both devices
must be updated together, because `SNAPSHOT_VERSION` moves to 4.

- **A note or a task is keyed by its uuid, not by its integer row id.** Two devices
  that each filed a note under row 1 hold two notes — the integer is a per-device
  watermark and the uuid is the name — so the merge no longer renumbers the organizer,
  and a reply's `ref_note` follows its parent to the id it actually landed under here
- **A conflict is settled once, by the revision** (`"{millis:013}-{device}"`, compared
  as a string): the newer copy stands, on both ends, in the round that finds it. The
  old rule kept this device's copy *and wrote it into its shadow*, so the next round
  read the other device's row as a one-sided edit and settled the same argument again,
  the other way
- **Every organizer write here stamps that revision**, and it is stamped in the one
  funnel every write already passes through (`apply` / `apply_all`) rather than at the
  dozen call sites that build the rows. `Organizer` therefore holds this device's id,
  read once when the session opens; the `before` half of an update is deliberately left
  alone, so one 撤销 puts a row back looking as old as it was instead of newer
- **A bin and a restore are writes like any other**, which is why the revision is a
  field of its own: `edited` deliberately does not move when a row is binned, so a bin
  and its restore would otherwise carry the same stamp with nothing to order them
- **A purge still stays purged**: it is the one removal with no row to carry it, so the
  per-peer shadow remains what tells "this device never had the row" from "this device
  emptied it out of 回收站"
- New tests: `the_funnel_stamps_the_written_row_and_never_the_before_half`; the core's
  `the_uuid_is_the_key_not_the_integer_id`,
  `an_organizer_edit_lands_and_the_newer_revision_wins_a_double_edit`,
  `a_bin_travels_as_a_write_of_the_row_it_belongs_to` and the v30 migration step

## Unreleased — 同步：一次带表格的往返不再关掉本机同步

Two desktop-paired bugs, both about what this shell is allowed to *refuse*
(ADR-0024, ADR-0025; the desktop's halves are its ADR-0122 and ADR-0123).

### 对端有表格，本机照样同步

- **A `database` block no longer vetoes a round.** The gate scanned this device's
  blocks for a table and answered `Some`, and `Some` is the answer that keeps
  `Engine::start` from starting anything: no worker thread, no listening socket, no
  announcements, no pairing. One successful sync with a desktop that had a table
  anywhere in its library was therefore enough to switch this device's sync off for
  good — with a line telling the user to sync with the desktop they had just synced
  with. A table's *block* is a placeholder this shell already draws (▦ 数据库); its
  *rows* were never in that round's danger, because this build exports none and the
  desktop answers a phone's silence about databases with its own copy
- **The veto keeps one clause: this device's own attachment rows.** There is no door
  through which an attachment row can enter — inbound ones are dropped below, and
  `Job::AttachmentBytes` answers empty — so the only library that can grow one is a
  desktop's file copied onto the phone, and `replace_all` deliberately leaves the
  attachments table alone. Offering a peer a row with no file behind it is the case
  the veto was ever about
- **An inbound snapshot is trimmed at this door instead of refused.** A desktop
  library with a table or a picture in it used to answer 409, so its pages, notes and
  tasks went unsynced along with the tables. The rows are cleared off a clone of the
  inbound snapshot — which is what keeps them out of the shadow this device agrees to,
  and the reason an accepted attachment row would have been worse than a refusal — and
  the log says how many were dropped
- **An inbound push from a device that is not paired is refused.** The core's server
  marks whoever POSTs as `paired: true` on the strength of the snapshot naming itself,
  so the request cannot vouch for itself and this shell is the only place that can ask
- **The automatic cycle only dials a peer that announced in the last minute**, the same
  window the 在线 dot uses: a silent device is a device whose server stopped too, and
  the round that follows only times out

### 同步页说的还是那两件事

- The 同步 page's foot line now names what does not cross (**a table's contents, an
  attachment's bytes**) and where to edit a table (**the desktop**), rather than
  announcing that a library with either refuses to sync at all — which was the old
  rule, and no longer the gate's question
- New tests: `a_peers_table_does_not_switch_this_devices_sync_off` (the block travels,
  the rows do not, the page still offers a round), and the rewritten
  `a_library_this_build_cannot_carry_is_refused_rather_than_half_synced`, which now
  pins the single clause that remains


## Unreleased — 在系统浏览器中打开地址

The shell gains an OS-open path (ADR-0023), the Compose half of the desktop's
`open_link`.

### 链接卡片可以打开了

- **Tapping an embed card opens its address outside the app.** A 链接卡片 row is a
  placeholder with no text field, so the tap is free: it hands the address to an
  `Intent.ACTION_VIEW`, which is the browser's or the mail app's to render —
  exactly what the desktop shell's card does, and the only action an embed has.
- **The address passes two gates first.** A bare domain (`example.com/a`) gets an
  `https://` scheme, and only `http` / `https` / `mailto` addresses reach the
  system — the same allow-list `quire-core::embed::is_openable` keeps, so a
  `file:` or `javascript:` address a document carries cannot act on the device.
- **Not yet: a link inside a paragraph.** Compose 1.6 has no link annotation for a
  text field, and intercepting taps there would fight the caret and the IME, so
  inline link marks stay styled but inert for now (ADR-0023).
- New test: `LinksTest` pins the scheme rule and the allow-list against the same
  cases the core's own `embed` test uses.

## Unreleased — 筛选预填与 打开笔记页自动弹出输入框

Two alignments against the reference app's inbox, both about the tag filter
(ADR-0022; the desktop shell has the same pair, its ADR-0117).

### The composer inherits the filter

- **Tapping ＋ on 收件箱 with a tag filter on opens the field with `#当前标签 `
  already in it** — the reference's own habit, and one 任务's ＋ has had all along.
  The two buttons now share one `composerSeed`, which is also the reference's
  priority order: a draft already in hand wins over the preset, so a sheet
  dismissed mid-sentence still loses nothing.
- **The pre-filled token is not in the way of the caret any more.** The overlay
  seeds its `TextFieldValue` with the caret after the text; it started at 0, which
  would put the first keystroke in front of the preset (so 任务's pre-fill was
  already writing rows the tag never reached).
- **➤ merges the filter into the new task**: the `#tokens` in the line plus the
  include path, deduplicated — `(tags + listOfNotNull(currentTag)).distinct()`,
  the reference's own line. Editing or deleting the preset therefore no longer
  means the task leaves the filter it was made in. The board column's ＋ gets the
  same tags.

### 打开笔记页时自动弹出输入框

- **A new row in Settings, under 笔记**: with it on (the default) arriving at
  收件箱 — the drawer row, or a cold start that lands there — opens the capture
  overlay with the caret in it, ready to type. Off means the list opens on its own.
- It is the **library's** row, not the device's: `notes.auto_input` round-trips
  through the bridge (`setAutoInput` → `Request::SetAutoInput`) and is read back as
  `View.autoInput`, so the desktop shell reads the same value out of the same
  `quire.db`. An absent row means on — the shipped default.
- 任务 deliberately has no such switch: the reference sets 收件箱's inbox up this
  way and leaves its todo page alone.
- New test: `auto_input_defaults_on_and_the_switch_is_the_library_s`.

## Unreleased — AW's theme catalog

The desktop shell adopted ActivityWatch's theme table and this shell follows, so
the two agree about what a theme *is* (ADR-0021). Both shells read the same
`theme` row out of the same `quire.db`, so the ids — not the colours — are the
contract.

### Twelve palettes, chosen by name

- `ui/Theme.kt` gains `ThemePalette` + `ThemeCatalog`: `aw-qtui/src/theme.h`'s
  `kThemes[]`, field for field — 暗夜蓝 midnight (default) / 石墨灰 graphite /
  紫罗兰 violet / 森林绿 emerald / 琥珀暖 amber / 海洋青 ocean / 珊瑚红 rose /
  明亮 light, plus the four gradient themes 翡翠绿 jade / 深空蓝 deepblue /
  暮光紫 twilight / 荣艳红 crimson.
- `QuireColors` is no longer two instances but *derived* from one catalog row
  (`colorsFor`), following the desktop's `ui/Colors.slint` derivation token for
  token so the two shells cannot drift.

### The window is a ramp

- The four gradient themes paint a vertical ramp behind everything (`pageBrush` in
  `QuireApp`), with the `Scaffold` and the page bodies transparent so it is one
  surface rather than one per pane; the nine flat themes set `grad2 == bg`, so one
  rule draws both kinds. The top bars keep `colors.background`, which is where the
  desktop's title bar sits too.

### Settings

- 外观 is a swatch grid instead of three text rows: each card paints its own ramp
  in its own ink, so the grid is a preview rather than a legend — AW's own Android
  picker construction.
- **跟随系统** survives, narrowed: it is no longer the default and no longer a
  palette of its own — one card that resolves to `midnight` or `light`.
- A library with no `theme` row now opens in `midnight` (the desktop's default)
  rather than following the system.

### Also

- The bridge's `set_theme` validates against the catalog instead of
  `light|dark|system`, and the pre-catalog spelling `dark` is rewritten to
  `midnight` rather than rejected — a library left dark by the previous build does
  not snap to the default. New test:
  `the_pre_catalog_theme_spelling_still_resolves`.

## Unreleased — 回收站

The gap this README has named since the organizer landed ("a real 回收站 needs soft
delete in `quire-core` — a column, the store, the merge"), done on all three repos
together (ADR-0019, core ADR-0003). The pinned rev moves, and **snapshot version
2 → 3**, so this shell and the desktop ship together.

### A delete is a stamp

- The 🗑 and the selection bar's 删除 now write `deletedAt` on the row instead of
  removing it, so a delete is reversible twice over: the 撤销 bar for three seconds,
  and the bin for as long as the user wants. Only 彻底删除 — and 清空回收站 — remove
  a row.
- The bin is a **mode of the page**, not a third destination: the overflow's
  回收站/离开回收站 flips it, the title says which one is showing, and what the bin
  lists is the half the user is standing on.

### The bin

- Each binned card's or row's ⋯ carries its own two verbs — **恢复** (back where it
  was) and **彻底删除** — and the overflow's 清空回收站 purges the whole half as
  **one** space on the undo stack.
- The **search box applies to the bin** and the smart views, the list chips and the
  tag row do not: all four are questions about a *list*. Picking any of them closes
  the bin, and 多选 leaves with it — a pick is a set of rows on a list.
- **`edited` does not move** when a row is binned; the content did not change.
- 指令's `delete` now means *bin* — the same verb the 🗑 is — and a new `restore`
  action is its mirror.

### Also

- `OrgModel` grew `binNotes` / `binTasks` / `binCounts`, and every list, board,
  footer, chip and tag projection moved to the live half of the catalog. A binned
  reply leaves its thread, and a binned task leaves its list's chip count — the
  count of a thing nobody can see is a count that disagrees with the list.
- `OrgModelTest` +3 (65 JVM tests), the bridge's `session_test` +1.
- **Core rev `4899857 → fbfdaca`** and **snapshot version 3**: a peer that could not
  see the tombstone would read a binned row as an ordinary remote edit and
  resurrect it, so an older build refuses the sync instead.

## Unreleased — the AI round trip and the filter's other half

Three things the desktop shell had and this one did not — all shell-side: no
`quire-core` change and no rev bump (ADR-0019).

### 反向筛选

- The tag filter has **two halves**: the include path (tapping a chip) and the hidden
  set (each chip's **⊖**). Hiding `项目` hides its subtree and leaves `项目2` alone —
  the same segment boundary, with the answer turned around.
- The filter bar spells the hidden paths out under the breadcrumb, and its ✕ clears
  **both** halves; 清除过滤 clears the needle with them.
- **任务 has a tag row now.** It was the notes' page only, and the tasks' half folds
  the *tasks'* own tags — so a row answering about notes while tasks are on screen can
  no longer happen.

### 复制 carries a 唯一 ID

- Every 复制 — the selection bar's, 全部's, and a single row's — writes each row with
  `ID: <uuid>` (a note: its body or title, then the id; a task: title, 备注, then the
  id), or `local:<id>` for a row an older peer sent without a uuid.
- **任务 gains the copy verb it never had**: 复制 in the selection bar, 复制全部 in the
  overflow, and 复制 in a row's ⋯.

### 指令

- The overflow's **指令…** opens a paste box: a `{"operations":[…]}` batch applied in
  order as **one** 撤销 step. 复制示例 puts the desktop's own editable template on the
  clipboard, so the batch's shape is discoverable without a manual.
- An action a half cannot take is refused by name and counted (`指令完成：成功 N / 失败
  M`), and the line is shown even when a second batch repeats the last — the notice bar
  is no longer write-once.

### Also

- `OrgModelTest` grew six tests: the note and task copy texts with their uuids, the
  tasks' own tag row, the exclude half and its `项目2` boundary, and the 排除 line.
- The dead `orgNoteTitle` / `orgNoteBody` / `orgNoteTags` view-model wrappers are gone;
  a note's write path is `orgNoteContent` — its text and tags in one step — which is
  what the UI has always used.

## 0.6.0 — 层级标签, 转为待办, 多选

The rest of what the reference app's 收件箱 and 任务 offer that this shell did not
(ADR-0018). All three are shell-side: no `quire-core` change and no rev bump, so
the library this reads is the same one the other two shells read.

### 标签 are paths

- A tag may be `项目/工作/ActivityWatch`. The filter is a **segment-boundary
  prefix** — `项目` keeps `项目` and `项目/工作` and drops `项目2`, which a plain
  prefix test would keep.
- The chips row shows **one level**: the direct children of the path being filtered,
  each carrying how many notes tapping it would leave on screen. `项目` → `工作` →
  `ActivityWatch` is three taps.
- A filter bar under the row carries the breadcrumb, **↑ 返回上级** one level, and
  **✕ 清除**. A tag's card and detail line read as `#项目 / 工作`.

### 转为待办

- A note's ⋯ turns it into a 收集箱 task and removes the note, with no confirmation
  dialog: the title is the note's own title or its first line with the markdown
  that opens it stripped (50 characters), the body travels whole as 备注, and the
  tags come along.
- The removal is the existing **deferred** delete, so the bar appears saying
  已转为待办 and one 撤销 puts the whole conversion back. The two writes are two
  steps on the organizer's stack, as the reference app's two requests also are.

### 多选

- A **long press** on a row starts 多选 with that row picked — a finger cannot
  hover, and a gesture nobody can discover must not be the only way — and the ⋯
  menu's 多选 starts it empty.
- The toolbar becomes the selection's own bar: 已选 N 项 · **全选** · the verb · ✕.
  收件箱's verb is 删除 (with 复制 above it in the bar); 任务's is 完成 and 删除.
- 全选 covers what the page is *showing*: the filter decides, and a row inside its
  撤销 window is not on screen and is not in it.
- The picked ids live in the view model, so a rotation keeps them and a filter that
  hides a picked row does not unpick it. The board is not selectable — it is a
  "what is left" view with no room for a selection bar.

### Also

- The merge's **conflicts** are no longer dropped on the floor: when both sides
  edited the same row and the local copy won, a `冲突：…` line naming the row goes
  into the 同步 page's 最近记录 — the reference app's 冲突 list, narrowed to the one
  surface this protocol has. A Rust test pins it.
- `OrgModelTest` grew seven tests: the subtree filter and its `项目2` boundary, the
  one-level chip row and its once-per-prefix count, the breadcrumb walk, and the
  title 转为待办 gives a note.

## 0.5.1 — the workshop deploy, and the local copy of a release

`just deploy-workshop` (ADR-0017): bump the patch, build the signed release APK,
commit and push the bump, then copy the APK to
`C:\workshop\quire-compose-<version>\quire-compose-<version>.apk` — the user's own
drop zone, which holds one folder per release of several applications
(`aura-1.2.6`, `aw-qtui-0.1.36`, `quire-desktop-0.1.4`).

- The **local** door a release leaves by, beside `just release-publish`, which is
  the door Obtainium installs from. Each advances the version, so they are two
  independent acts rather than two halves of one.
- The APK is verified **signed** (`apksigner verify --print-certs`) before it is
  copied. The keystore lives in the user's own directory, outside this repository,
  and without it the build yields an *unsigned* release APK — which installs
  nowhere, and the workshop is where one gets picked up from.
- The folder name carries the shell (`quire-compose-`, not a bare `quire-`): the
  drop zone holds several applications and this family has two Android shells in
  it. The file inside keeps the name the GitHub release uses, so the local copy and
  the published asset are the same name over the same bytes.

## 0.5.0 — 同步: the shell's half of the LAN protocol, and a page to drive it

`quire-core` has shipped the whole sync protocol since the beginning of this
project — the HTTP server, UDP discovery, the version-2 snapshot and the
three-way merge — and no shell here wired it. This slice wires it, and adds the
two halves the core leaves to a shell (ADR-0016).

### A 同步 destination

- A fourth drawer row, and a page of its own: a discovery banner, 本机 address and
  id, **已配对的设备** (在线/离线, 上次同步, 立即同步, 忘记), **已发现的设备**
  (发起配对), 按地址添加 for a network where the announcement cannot get through,
  the interval presets (10 秒 / 1 分 / 5 分 / 30 分 / 仅手动), 本机别名, and the last
  dozen log lines.
- **Opening the page is what puts this device on the LAN.** The engine — four
  threads and a listening socket — starts on the first request, so an app that
  never shows 同步 still listens on nothing.

### The two halves the core leaves out

- `rust/src/sync.rs`: the snapshot is read out of the workspace (flush, then the
  file), and a merged snapshot is written back — `replace_all` for the document
  half with `meta`/`settings` handed back untouched, and row-level `Change`s for
  the organizer, which is not part of a `PersistedState`. The session then
  rebuilds what it holds in memory and drops the undo stacks.
- The engine's jobs are answered on the existing one-second tick, so no second
  timer exists; a step that cannot be answered drops its reply channel, so a peer
  fails loudly rather than being handed an empty workspace.
- Identity, the peer book, the log and the per-peer shadows are the same
  `sync.*` `settings` rows the desktop and Slint shells already use, so a library
  carried between shells keeps its pairings.

### What it deliberately will not do

- **A library with a database or an attachment refuses to sync**, and says why on
  the page. This shell models neither, and a snapshot that dropped them would make
  a peer's merge read the absence as a deletion — so the engine is not started and
  an inbound snapshot carrying either is refused. Losing a user's databases to a
  phone is not a bug worth shipping.
- The read-only LAN **share** (port 5877) is still not wired, and neither are the
  reference app's pairing codes, conflict lists, per-device statistics or
  cloud/backup/WiFi-transfer siblings — `quire-core` has none of those.

### Also

- `SyncModelTest` pins the bridge's `sync` block key by key: it is a contract
  between two languages that no compiler checks. Real `org.json` is on the test
  classpath for it (the framework's is a stub under a JVM test).
- Two Rust tests: the gate, and an export → merge → apply → re-export round trip
  that asserts a peer's change lands, that a comment arrives carrying its ref, and
  that the `settings` rows survive the bulk replace.

## 0.4.0 — 收件箱 as home, an instant capture, undo-able deletes, and 引用

The alignment pass against the reference app (ADR-0015): four things this shell
already did, done the way the app it was ported from does them.

### 收件箱 is home

- The app opens on 收件箱, and the back gesture returns there from 任务 and from a
  document page rather than leaving the app. Only 收件箱 hands the gesture to the
  system.
- A page is reached from the drawer's tree, which now closes the drawer and
  switches to the document — before this, tapping a page changed what was open
  behind a 收件箱 that stayed on screen.
- Opening the drawer drops the open page's focus, and the IME with it, on every
  destination.

### Capture is instant

- The ＋ opens a **non-animated overlay** instead of a `ModalBottomSheet`. The
  sheet's spring — a scrim fade and a two-stage expand — was what the keyboard had
  to wait behind; the field now asks for the caret on the frame it appears.
- Tap the scrim or press back to dismiss. The draft still survives either, and the
  swipe-down is gone with the sheet.

### Delete is undo-able

- Deleting a note or a task hides the row at once and shows a **撤销** bar for three
  seconds; the row is really deleted only when it expires, so 撤销 drops work that
  was never sent. Both row menus and 删除任务 go through it.
- The delete confirmation dialog is gone — the bar is what it was standing in for.
- **No persistent 回收站 yet**: that needs soft delete in `quire-core`, which is a
  cross-repo slice of its own (ADR-0015).

### Notes get a page, and comments

- Tapping a note opens it on a page of its own: its body (committing body and tags
  together, as before), its tags, its replies, and a **详细信息** sheet listing id,
  created, edited, tags, length, pinned, ref and comment count. The reference's
  历史 / 恢复版本 has no counterpart in the core, and the sheet says so.
- **评论 / 引用**: a comment is an ordinary note carrying a reference to the note it
  answers. A reply's card draws a muted `↩ <parent's first line>` that jumps to the
  parent (clearing the filter first if the parent is hidden by it), and the parent's
  page has a 评论 section listing them. It is all a projection of the one catalog.
- `quire-core` gained `notes.ref_note` — its ADR-0001, migration 27 — and this
  shell pins the rev that carries it. A dangling ref is tolerated end to end.

### Also

- The bridge's `session_test` gained the comment's ref round trip; the core gained a
  migration test and two merge tests (a comment following a renumbered parent, and
  an orphan ref surviving untouched).

## 0.3.0 — the organizer, rebuilt to look like the app it was ported from

The shape of the 笔记 / 任务 slice was wrong: it was the Slint shell's, not the
reference app's. Three things were put right (ADR-0013, ADR-0014).

### 收件箱 and 任务 are two pages, not two tabs

- The 笔记 / 任务 chips are gone. Each page has its own drawer row, its own toolbar
  and its own state; the drawer is the only thing between them.
- 收件箱's toolbar: 搜索 · 排序（最新创建 / 最新更新 / 按内容）· 撤销 / 重做 · ⋯（清除过滤,
  复制全部）.
- 任务's toolbar: the same three, with its own five-item sort menu and ⋯（列表 /
  平铺 / 新建清单）.
- 搜索 is a toggle, as in the reference app: the field appears under the bar and
  clearing it clears the filter.
- The back gesture walks out of a row's form, then out of the page.

### Capture floats

- **The round ＋ opens a bottom sheet**, not a row in the list: a multi-line field,
  a markdown toolbar (`#`, `B`, `/`, `•`, `1.`), a round ➤ and no cancel button —
  a swipe down is one.
- The toolbar's rules are `MarkdownText`'s, pure functions with their own tests:
  a heading cycle that replaces a list marker instead of stacking on it, a bold
  toggle that unwraps what it wrapped, and a `#`-scan that does not call "issue
  #3" a tag named 3.
- A `#token` being typed raises the tag suggestions above the field.
- The draft lives in the view model: a sheet swiped away mid-sentence loses
  nothing.
- A note is created with its text **and** the tags its `#tokens` name in one
  command (`orgAddNote`), and a task in one too (`orgQuickAdd` now carries tags) —
  so one 撤销 puts the whole row away, with no half-built note in between.

### A note is a card; a task is a glass row

- Note cards: the text (up to eight lines), its tags on an accent line, its age
  bottom-right, a ⚑ when pinned and a ⋯ in the corner. A note the desktop made
  with a title and no body falls back to the title.
- Task rows: title, then a meta line carrying the list's colour dot, the priority
  glyph, the deadline badge, the checklist count, and the tags pushed right.
- Both sit on a translucent "glass" plate (`QuireColors.card`), which is what the
  reference app draws its rows on.
- The footer is a 4 dp progress bar and 已完成 X / Y, not a chip row.
- Four new sort slots for tasks — 最近添加 and 反向 alongside 默认排序 — matching the
  reference app's own menu.

### Also

- `MarkdownTextTest`: 15 JVM tests over the toolbar's rules and the tag scan.
- `OrgModelTest` grew the new sorts and the note card's fallback.
- Fixed on the device: the notes tab's own bar clipped a squeezed title to "任"
  (the view switch moved into the overflow and the title got a floor), and the
  progress footer sat under the ＋.

## 0.2.0 — SPEC §四十一: 笔记 and 任务

The organizer, which PLAN called M2 and the first slice shipped without. The
second top-level area, wired to the model `quire-core` already carried.

### The area

- Two drawer rows (笔记 / 任务) lead into it; the open page is not replaced and is
  exactly where it was on the way back (ADR-0013).
- The bar carries the two tabs, the ＋ and the **area's own undo and redo** —
  `core::ORGANIZER_STACK`, a page id no page can hold, so a 撤销 here can never
  reach a page's edits and vice versa.
- The back gesture walks out of a row's form, then out of the area.

### 笔记

- Title, body, tags, pin, and the age on every row.
- Rows are read pinned-first then most-recently-edited, with the body's first line
  as the excerpt; the tag column is a fold of the notes, busiest first.
- A ＋ makes one and puts the caret in its title.

### 任务

- The five smart views 收集箱 / 今天 / 近七天 / 全部 / 已完成, the three sorts
  添加顺序 / 优先级 / 截止日期, and one needle per tab.
- The quick-add line (a task typed into 今天 is due today), the footer's
  显示已完成 switch and 已完成 X / Y, and per-row ⋯ for open / tick / move / delete.
- The detail form: list, priority, deadline (with 今天 and 清除), repeat, tags,
  notes, and a checklist whose ＋ line puts the caret in the new row.
- **平铺**: one column per list on cards, with a **long-press drag** across columns
  to move a task between lists — and the same move in the ⋯ menu, because a
  gesture nobody can discover must not be the only way.
- Lists: create (named up front), rename, recolour and delete, the last filing its
  tasks in the inbox in one undoable step. The Slint shells declare those three
  callbacks and never wire them; this shell does.

### The bridge

- `rust/src/org.rs`: the area's writes — three id watermarks seeded from the
  loaded catalog, both instants stamped shell-side, one command funnel, and a
  no-op edit that is not a step.
- The reply carries the catalog: every note, task and list, unfiltered. The five
  views, the three sorts and the badges are derived in Kotlin, so a filter change
  costs no round trip (ADR-0011).
- 14 more host tests, driving the same session the JVM drives.

### Also

- `OrgModelTest`: 22 JVM tests over the projection rules — the week's boundary, the
  undated-last sort, the dangling-list fold to the inbox, a finished task never
  being overdue, the chip row lighting exactly one half of the selector.
- The device's own day, not UTC, decides 今天 (ADR-0012).
- Fixed while verifying on the device: the sort row's label wrapped to two lines
  and the priority/checklist rows did the same, the subtask box reserved 152 dp in
  a scrolling form, and the board's drag overlay was positioned in px where it
  meant dp.

## 0.1.0 — the first slice

The native Android shell: Kotlin + Jetpack Compose over `quire-core`. Installs
beside the Rust shell (`dev.quire.android`) and reads the same library.

### The bridge

- A new Rust crate, `rust/quire-bridge`, compiles to `libquire_bridge.so` and
  exports four JNI symbols. One JSON request in, one JSON reply out.
- `cargo test` covers the whole protocol on the host — no emulator, no JVM:
  open, page CRUD, block editing, undo/redo, folding, locking, recents, themes,
  and the error paths.
- `cargo ndk` builds the one ABI the app ships (arm64-v8a) and Gradle packages
  the result as an ordinary prebuilt library. Without a Rust toolchain the task
  disables itself and the app says so instead of failing the build.

### Pages

- The page tree with nesting, per-branch folding, favorites and recents, all
  persisted under the keys the other shells read (`sidebar.expanded`, `recents`).
- Create, rename, delete (with the subtree), favorite and lock, with a long press
  on a page row opening its menu.
- The tree opens where the session last was, falling back to the first page in
  tree order.

### The editor

- Paragraphs, headings 1–3, bullets, numbered lists (counted per level), to-dos,
  quotes, code blocks (with their language), callouts, toggles and dividers.
- Enter asks for the next block through the IME's own action button; the caret
  follows the block that was created.
- The ⋮ handle appears on the selected row and opens the block menu — kind,
  move, indent, outdent, insert, delete.
- Undo and redo in the top bar, disabled when the core's own stacks say there is
  nothing to walk.
- Inline marks painted from the core's byte offsets: bold, italic, strike, code,
  links, mentions, dates (ADR-0008).
- Block colours (text and background) come through from the shared model, so a
  page coloured on the desktop reads the same here.

### Shell

- Light and dark in the shared palette, `跟随系统` by default, in Settings rather
  than on the main screen (ADR-0006).
- A startup notice when the library was recovered from a backup, and an error
  surface when it cannot be opened at all.

### Known limitations

- Tables, columns, formulas, tables of contents, link cards, synced mirrors and
  databases render as labelled placeholders: movable and deletable, not editable.
- Images and files show their attachment id, not the picture.
- The notes & tasks organizer, search, and LAN share/sync are not wired yet.
- Backspace on an empty block does not merge it upwards — a soft keyboard's
  backspace is not a key event a Compose text field can observe.
