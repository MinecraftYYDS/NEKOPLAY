package cc.catsuki.nekoplay

/** 内置主题（只换配色）与内置皮肤（配色 + 边框 / 形状 / 按钮 / 壳层 / 装饰图层） */
internal object SkinBuiltins {
    /** 只换配色的内置主题（原「主题系统」，id 保持不变以便迁移旧设置） */
    private fun theme(id: String, name: String, dark: Boolean, page: String, sheet: String, bar: String, accent: String, ink: String, muted: String) =
        SkinPack(id, name, "官方", builtin = true, palette = ThemePack(id, name, "官方", dark = dark, page = page, sheet = sheet, bar = bar, accent = accent, ink = ink, muted = muted, builtin = true))

    val ALL: List<SkinPack> = listOf(
        theme("builtin_benchlab", "BenchLab", false, "#D3E5EA", "#E2EDEE", "#CBE0E7", "#1A4BE0", "#0E1117", "#46505E"),
        theme("builtin_sakura", "樱吹雪", false, "#F6E9EE", "#FBF2F5", "#EEDAE2", "#D9386A", "#23141B", "#705360"),
        theme("builtin_matcha", "抹茶纸墨", false, "#E4ECE0", "#EFF4EC", "#D7E3D2", "#2B6E47", "#16211A", "#526658"),
        theme("builtin_cyber", "赛博青", true, "#11141C", "#181D29", "#0C0E14", "#00D4FF", "#EAF4FF", "#8A9BB3"),
        theme("builtin_midnight", "午夜紫", true, "#171624", "#211F33", "#12111D", "#9B72FF", "#EFEAFF", "#9A93B8"),
        // 1. 赛博切角：45°切角 + 霓虹青发光边框 + 胶囊切角按钮 + 悬浮底栏 + 前景细框
        SkinPack(
            id = "skin_cyber_cut",
            name = "赛博切角",
            author = "官方",
            builtin = true,
            palette = ThemePack("skin_cyber_cut_pal", "赛博切角", "官方", dark = true, flat = false, page = "#0E121A", sheet = "#151B27", bar = "#0B0E15", accent = "#00D4FF", ink = "#EAF4FF",
                muted = "#889BB5", builtin = true),
            defaultBorder = SkinBorder(SkinBorderMode.Glow, 1.2f, "\$accent@55"),
            defaultShape = SkinShape("cut", 10f, 0f, 10f, 0f),
            coverShape = SkinShape("cut", 14f, 0f, 14f, 0f),
            coverBorder = SkinBorder(SkinBorderMode.Glow, 1.6f, "\$accent@75"),
            shell = SkinShell(
                sidebarPos = "left",
                sidebarWidthDp = 224f,
                sidebarZIndex = 220f,
                sidebarBorder = SkinBorder(SkinBorderMode.Solid, 1f, "\$accent@35", top = false, right = true, bottom = false, left = false),
                miniBarPos = "floatBottom",
                miniBarMarginDp = 12f,
                miniBarZIndex = 320f,
                miniBarShape = SkinShape("cut", 12f, 0f, 12f, 0f),
                miniBarBorder = SkinBorder(SkinBorderMode.Glow, 1.2f, "\$accent@60"),
            ),
            buttons = mapOf(
                "default" to SkinButtonStyle(
                    shape = SkinShape("cut", 8f, 0f, 8f, 0f),
                    border = SkinBorder(SkinBorderMode.Solid, 1f, "\$accent@45"),
                    pressed = SkinButtonState(scale = 0.94f),
                ),
                "primary" to SkinButtonStyle(
                    shape = SkinShape("cut", 10f, 0f, 10f, 0f),
                    border = SkinBorder(SkinBorderMode.Glow, 1.5f, "\$accent"),
                    surface = SkinSurface(gradient = listOf("#00D4FF", "#1A4BE0"), gradientAngle = 135f),
                    normal = SkinButtonState(fg = "#FFFFFF"),
                ),
                "btn.play" to SkinButtonStyle(
                    w = 46f, h = 46f, zIndex = 260f,
                    shape = SkinShape("cut", 12f, 0f, 12f, 0f),
                    border = SkinBorder(SkinBorderMode.Glow, 1.8f, "\$accent"),
                    surface = SkinSurface(gradient = listOf("#00D4FF", "#1A4BE0"), gradientAngle = 135f, shadowDp = 8f),
                ),
            ),
            layers = listOf(
                SkinLayer(
                    id = "cyber_hud_tag", page = "player", type = "text",
                    anchor = SkinAnchor.TopEnd, x = SkinDim.DpVal(-18f), y = SkinDim.DpVal(14f),
                    zIndex = 340f, hitTest = false, text = "{{audio.format}} · {{audio.kbps}}",
                    textSize = 10f, textColor = "\$accent@65", mono = true,
                ),
            ),
        ),
        // 2. 毛玻璃胶囊：大圆角 + 玻璃高光描边 + 悬浮圆角播放条 + 圆形播放按钮
        SkinPack(
            id = "skin_glass_pill",
            name = "毛玻璃胶囊",
            author = "官方",
            builtin = true,
            palette = ThemePack("skin_glass_pill_pal", "毛玻璃胶囊", "官方", dark = false, flat = true, page = "#EAF0F6", sheet = "#F7FAFD", bar = "#FFFFFF", accent = "#3B6EF5", ink = "#141A24",
                muted = "#5C6B7F", builtin = true),
            defaultBorder = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$ink@16"),
            defaultShape = SkinShape.uniform(14f),
            coverShape = SkinShape.uniform(16f),
            coverBorder = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$ink@18"),
            shell = SkinShell(
                sidebarPos = "left",
                sidebarWidthDp = 232f,
                miniBarPos = "floatBottom",
                miniBarMarginDp = 14f,
                miniBarZIndex = 320f,
                miniBarShape = SkinShape.uniform(22f),
                miniBarBorder = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$ink@16"),
                miniBarSurface = SkinSurface(bgColor = "\$sheet@90", shadowDp = 10f),
            ),
            buttons = mapOf(
                "default" to SkinButtonStyle(shape = SkinShape.uniform(999f), border = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$ink@20"), surface = SkinSurface(bgColor = "\$sheet@72")),
                "primary" to SkinButtonStyle(shape = SkinShape.uniform(999f), surface = SkinSurface(bgColor = "\$accent", shadowDp = 6f), normal = SkinButtonState(fg = "#FFFFFF")),
                "btn.play" to SkinButtonStyle(w = 46f, h = 46f, zIndex = 260f, shape = SkinShape.uniform(999f), surface = SkinSurface(bgColor = "\$accent", shadowDp = 8f)),
            ),
        ),
        // 3. 复古双线仪：双线上下边框 + 琥珀高亮 + 右侧栏布局 + 复古角标
        SkinPack(
            id = "skin_retro_deck",
            name = "复古双线仪",
            author = "官方",
            builtin = true,
            palette = ThemePack("skin_retro_deck_pal", "复古双线仪", "官方", dark = true, flat = false, page = "#191714", sheet = "#221F1B", bar = "#141210", accent = "#F09A3E", ink = "#F3EADB",
                muted = "#A39784", builtin = true),
            defaultBorder = SkinBorder(SkinBorderMode.Double, 1.5f, "\$ink@40"),
            defaultShape = SkinShape.uniform(2f),
            coverShape = SkinShape.uniform(2f),
            coverBorder = SkinBorder(SkinBorderMode.Double, 2f, "\$accent@70"),
            shell = SkinShell(
                sidebarPos = "right",
                sidebarWidthDp = 224f,
                sidebarBorder = SkinBorder(SkinBorderMode.Double, 1.5f, "\$ink@35", top = false, right = false, bottom = false, left = true),
                miniBarPos = "bottom",
                miniBarBorder = SkinBorder(SkinBorderMode.Double, 2f, "\$accent@65", top = true, right = false, bottom = false, left = false),
            ),
            buttons = mapOf(
                "default" to SkinButtonStyle(shape = SkinShape.uniform(2f), border = SkinBorder(SkinBorderMode.Solid, 1f, "\$ink@45")),
                "primary" to SkinButtonStyle(shape = SkinShape.uniform(2f), border = SkinBorder(SkinBorderMode.Double, 1.5f, "\$accent"), surface = SkinSurface(bgColor = "\$accent"),
                    normal = SkinButtonState(fg = "#191714")),
                "btn.play" to SkinButtonStyle(w = 44f, h = 44f, shape = SkinShape.uniform(2f), border = SkinBorder(SkinBorderMode.Double, 1.5f, "\$accent"),
                    surface = SkinSurface(bgColor = "\$accent")),
            ),
            layers = listOf(
                SkinLayer(
                    id = "retro_frame", page = "global", type = "rect",
                    anchor = SkinAnchor.Center, w = SkinDim.Pct(0.99f), h = SkinDim.Pct(0.99f),
                    zIndex = 360f, hitTest = false,
                    border = SkinBorder(SkinBorderMode.Solid, 1f, "\$accent@20"),
                ),
            ),
        ),
        // 4. Frutiger Aero：晴空渐变 + 光面玻璃胶囊 + 水绿光球播放键 + 背景水泡与草地辉光
        SkinPack(
            id = "skin_frutiger_aero",
            name = "Frutiger Aero",
            author = "官方",
            builtin = true,
            palette = ThemePack("skin_frutiger_aero_pal", "Frutiger Aero", "官方", dark = false, flat = true, page = "#D3EFFA", sheet = "#F4FCFF", bar = "#A6DEF5",
                accent = "#0A8FD8", ink = "#0B2A3C", muted = "#4A6B7D", builtin = true),
            defaultBorder = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$accent@30"),
            defaultShape = SkinShape.uniform(12f),
            defaultSurface = SkinSurface(gradient = listOf("#F2FFFFFF", "#CCDDF4FC"), gradientAngle = 90f),
            coverShape = SkinShape.uniform(14f),
            coverBorder = SkinBorder(SkinBorderMode.GlassRim, 1.4f, "\$accent@45"),
            shell = SkinShell(
                sidebarPos = "left",
                sidebarWidthDp = 228f,
                sidebarBorder = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$accent@30", top = false, right = true, bottom = false, left = false),
                miniBarPos = "floatBottom",
                miniBarMarginDp = 12f,
                miniBarZIndex = 320f,
                miniBarShape = SkinShape.uniform(22f),
                miniBarBorder = SkinBorder(SkinBorderMode.GlassRim, 1.2f, "\$accent@35"),
                miniBarSurface = SkinSurface(gradient = listOf("#F7FFFFFF", "#D9CDEEFB"), gradientAngle = 90f, shadowDp = 10f),
            ),
            buttons = mapOf(
                // 光面胶囊：上白下浅蓝，像一颗凸起的玻璃按钮
                "default" to SkinButtonStyle(
                    shape = SkinShape.uniform(999f),
                    border = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$accent@40"),
                    surface = SkinSurface(gradient = listOf("#FFFFFF", "#D6F0FB"), gradientAngle = 90f),
                    pressed = SkinButtonState(scale = 0.95f),
                ),
                "primary" to SkinButtonStyle(
                    shape = SkinShape.uniform(999f),
                    border = SkinBorder(SkinBorderMode.GlassRim, 1f, "#0A6FB0"),
                    surface = SkinSurface(gradient = listOf("#9AE4FF", "#3DB8F4", "#0A8FD8", "#0A78C2"), gradientAngle = 90f, shadowDp = 6f),
                    normal = SkinButtonState(fg = "#FFFFFF"),
                ),
                "btn.play" to SkinButtonStyle(
                    w = 48f, h = 48f, zIndex = 260f,
                    shape = SkinShape.uniform(999f),
                    border = SkinBorder(SkinBorderMode.GlassRim, 1.4f, "#2E8A22"),
                    surface = SkinSurface(gradient = listOf("#C8F59A", "#6CCB3E", "#3A9E2A"), gradientAngle = 90f, shadowDp = 8f),
                    normal = SkinButtonState(fg = "#FFFFFF"),
                ),
            ),
            layers = listOf(
                // 底部草地辉光
                SkinLayer(
                    id = "aero_meadow", page = "global", type = "rect",
                    anchor = SkinAnchor.BottomCenter, w = SkinDim.Fill, h = SkinDim.Pct(0.3f), zIndex = 2f,
                    surface = SkinSurface(gradient = listOf("#0085D46A", "#0085D46A", "#3385D46A", "#6658C24A"), gradientAngle = 90f),
                ),
                // 背景水泡（全部穿透点击，只当装饰）
                aeroBubble("aero_bubble_sun", SkinAnchor.TopEnd, -40f, 30f, 220f, 0.55f, 4f),
                aeroBubble("aero_bubble_1", SkinAnchor.CenterStart, 28f, -60f, 96f, 0.7f, 5f),
                aeroBubble("aero_bubble_2", SkinAnchor.CenterStart, 110f, 20f, 40f, 0.75f, 6f),
                aeroBubble("aero_bubble_3", SkinAnchor.BottomEnd, -70f, -150f, 64f, 0.7f, 7f),
                aeroBubble("aero_bubble_4", SkinAnchor.BottomEnd, -30f, -230f, 26f, 0.8f, 8f),
            ),
        ),
    )

    /** Frutiger Aero 背景水泡：左上高光、右下反光的玻璃球（45° 渐变起点在左上） */
    private fun aeroBubble(id: String, anchor: SkinAnchor, x: Float, y: Float, size: Float, alpha: Float, z: Float) = SkinLayer(
        id = id, page = "global", type = "rect", anchor = anchor,
        x = SkinDim.DpVal(x), y = SkinDim.DpVal(y), w = SkinDim.DpVal(size), h = SkinDim.DpVal(size),
        zIndex = z, alpha = alpha,
        shape = SkinShape.uniform(999f),
        border = SkinBorder(SkinBorderMode.GlassRim, 1f, "\$accent@35"),
        surface = SkinSurface(gradient = listOf("#E6FFFFFF", "#40FFFFFF", "#1A7FD0F0", "#4D9BE3FF"), gradientAngle = 45f),
    )
}
