import { expect, test } from '@playwright/test'
import { signUpViaApi } from '../support/api'
import { codeSentTo } from '../support/mailpit'
import { signIn } from '../support/ui'

test('a forgotten password is reset with the emailed code, then changed in the settings', async ({ page }) => {
  const user = await signUpViaApi('password')
  const reset = { ...user, password: 'e2e-reset-password' }
  const changed = { ...user, password: 'e2e-changed-password' }

  await page.goto('/sign-in')
  await page.getByRole('link', { name: 'Forgot password?' }).click()
  const since = new Date()
  await page.getByLabel('Email').fill(user.email)
  await page.getByRole('button', { name: 'Email me a code' }).click()
  await page.getByLabel('Code').fill(await codeSentTo(user.email, since, /reset your password/))
  await page.getByRole('button', { name: 'Continue' }).click()
  await page.getByLabel('Password').fill(reset.password)
  await page.getByRole('button', { name: 'Change password' }).click()
  await expect(page.getByText('Your password is changed. Sign in with the new one.')).toBeVisible()

  await signIn(page, reset)
  await page.goto('/settings/password')
  await page.getByLabel('Current password').fill(reset.password)
  await page.getByRole('button', { name: 'Continue' }).click()
  await page.getByLabel('Password').fill(changed.password)
  await page.getByRole('button', { name: 'Change password' }).click()
  await expect(page.getByRole('heading', { name: 'Your password is changed.' })).toBeVisible()

  await page.context().clearCookies()
  await signIn(page, changed)
})
