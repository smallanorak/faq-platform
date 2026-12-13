// 设计 token 守卫：只拦两类真实伤过的写法，不做通用风格检查，避免误报
module.exports = {
  // .vue 里内联样式要按 HTML 解析，纯 .css 仍按 CSS 解析
  customSyntax: 'postcss-html',
  rules: {
    // 半像素字号（11.5px / 12.5px / 10.5px）在缩放与非整数 DPR 下会发虚，一律不许
    'declaration-property-value-disallowed-list': {
      'font-size': ['/\\d+\\.\\d+px/']
    },
    // 颜色只能来自 tokens.css，业务样式里不许写死 hex
    'color-no-hex': true
  },
  overrides: [
    {
      files: ['**/*.css'],
      customSyntax: 'postcss'
    },
    {
      // token 定义处本来就该写 hex
      files: ['src/tokens.css'],
      rules: { 'color-no-hex': null }
    }
  ]
}