# 小程序本地视觉资源

新用户引导的 [9 张本地缩略图](interest-welcome/)沿用场景 v2 的素材键，合计 122,333 字节。原图、作者和许可见[场景照片来源](../../../../docs/02-需求文档/2026-12-17-场景库扩充与写实摄影/04-补充照片来源.json)，九项均标注为 CC0 1.0。[组件](../components/interest-welcome/index.ts)维护频道与素材键的对应关系。

小程序「整体」页的女款 `overall-design-example.jpg` 与男款 `overall-design-example-male.jpg` 均由内置 ImageGen 生成。每张图用头肩近景和全身照展示同一位虚构模特。女款和男款分别等比例缩小为 817×950 和 760×950，导出为 JPEG。图注由页面渲染。

<details>
<summary>女款生成提示词</summary>

```text
Use case: photorealistic-natural.
Create a single portrait 4:5 fashion editorial diptych for a mobile app’s full-look example. Two vertical photos sit directly side by side, with a clean straight seam at about 43% width. Both photos depict the same fictional East Asian adult woman in the same understated everyday outfit, with the same haircut and pale warm-neutral studio backdrop.
Left: head-and-shoulders three-quarter closeup, with her entire short dark textured bob, subtle side part, and facial outline clearly visible. Right: relaxed standing full-body photo from head to shoes, showing the same hairstyle, muted sage tailored jacket, ivory knit top, straight charcoal trousers and simple black flats. Keep the outfit silhouette and fabric texture distinct. Soft directional daylight, natural skin texture, restrained tones and realistic proportions. Both the crown of her hair and her shoes have comfortable breathing room from the outer edges.
The image is the photograph pair only. No text, labels, graphics, logos, borders, extra panels, or people.
```

</details>

<details>
<summary>男款生成提示词</summary>

```text
Use case: photorealistic-natural.
Create a single vertical fashion editorial diptych, about 4:5, for a mobile app’s men's full-look example. Two shots sit directly side by side, with a straight seam at about 45% width. Both shots depict the same fictional East Asian adult man with identical dark short textured hair, identical clothes and a warm beige studio backdrop in soft, directional daylight.
Left: close head-and-shoulders portrait from a slight three-quarter angle, with all his short layered hair, natural side sweep, and facial outline readable at small size. Right: full-body standing portrait, with the same hairstyle and the full outfit visible from head to feet. He wears a muted olive relaxed overshirt, ivory crewneck, dark charcoal straight-leg trousers and simple dark leather shoes. Use natural skin and textile texture, gentle warmth, unforced posture, and clear headroom and floor around the shoes.
The file is the two photographs as one edge-to-edge picture. No text, logos, watermark, decorative border, extra people, or panels.
```

</details>

原生底部导航的房子、星光、衣服和人物图标取自[方案 B 预览](../../../../docs/02-需求文档/2026-11-13-小程序视觉优化/12-底部导航选中态预览.html)中的 SVG 路径。按 24×24 画布、1.9 线宽和圆角端点绘制，导出 81×81 透明 PNG。默认图标为灰色线框（`#899899`），选中图标为青绿色实心（`#009E83`），房子门洞留空。文字颜色和两套图标路径见 [app.json](../app.json) 的 `tabBar`。

操作图标采用 Lucide Static 0.468.0 官方字体。创作菜单和衣橱空状态保留原有的 81×81 线框图标。`sparkles.png` 和 `shirt.png` 为深青绿（`#007765`），`sparkles-muted.png` 和 `shirt-muted.png` 为灰色（`#596D6E`）。它们与底部导航的图标分开维护。

其余操作图标使用 96×96 透明 PNG。常规颜色为 `#007765`，浅色箭头为 `#FFFFFF`。构建直接复制 PNG，页面通过本地路径加载。

图标字体及字符映射分别取自固定版本的[官方字体分发](https://cdn.jsdelivr.net/npm/lucide-static@0.468.0/font/lucide.ttf)与[字符表](https://cdn.jsdelivr.net/npm/lucide-static@0.468.0/font/lucide.css)，完整许可保存在[LICENSE.txt](icons/LICENSE.txt)。Lucide采用ISC许可，部分源自Feather的图形保留其MIT版权声明。

操作图形使用 `calendar-days`、`arrow-up-right`、`chevron-right`、`plus`、`heart`、`camera`、`ruler`、`user-round`、`images`、`shield-check`、`x`、`sliders-horizontal`、`image`、`check`。文件名按小程序页面所需语义命名。

图库卡片和详情中的已收藏标记使用珊瑚橙实心爱心 `heart-filled.png`（`#DB4B45`）。未收藏状态和收藏入口使用深青绿空心爱心 `heart.png`。两者共用同一轮廓和透明边距。
