import { expect, test } from '@playwright/test'

test('登录页可渲染并切换到注册页签', async ({ page }) => {
  await page.goto('/console/#/login')

  const activePane = page.locator('.el-tab-pane:visible')

  await expect(page.getByRole('heading', { name: 'FAQ Platform' })).toBeVisible()
  await expect(activePane.getByPlaceholder('11 位手机号')).toBeVisible()

  await page.getByRole('tab', { name: '注册' }).click()
  await expect(activePane.getByPlaceholder('例如：青岛某某科技')).toBeVisible()
})
