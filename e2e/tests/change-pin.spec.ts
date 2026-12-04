import { expect, test } from '@playwright/test'
import { cardsOf, issueCard, signUpViaApi } from '../support/api'
import { fundCard } from '../support/db'
import { codeSentTo, linkSentTo } from '../support/mailpit'
import { enterPin, signIn } from '../support/ui'

test('change PIN with the current PIN; the emailed link signs out every device', async ({ page, browser }) => {
  const user = await signUpViaApi('pin')
  await fundCard(await issueCard(user), user.email, '10.00')
  const newPin = '135792'

  await signIn(page, user)
  await page.goto('/settings/pin')
  const since = new Date()
  await enterPin(page, user.pin)
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Choose a new PIN' })).toBeVisible()
  await enterPin(page, newPin)
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Repeat your PIN' })).toBeVisible()
  await enterPin(page, newPin)
  await page.getByRole('button', { name: 'Change PIN' }).click()
  await expect(page.getByRole('heading', { name: 'Your PIN is changed.' })).toBeVisible()

  const revokeUrl = await linkSentTo(user.email, since, /PIN was changed/)

  await page.goto('/pay')
  await page.getByLabel('Phone number').fill('050 765 43 21')
  await page.getByLabel('Amount').fill('1')
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Confirm payment' })).toBeVisible()
  await enterPin(page, user.pin) // the old one
  await page.getByRole('button', { name: 'Pay' }).click()
  await expect(page.getByText('Wrong PIN. Try again.')).toBeVisible()
  await enterPin(page, newPin)
  await page.getByRole('button', { name: 'Pay' }).click()
  await expect(page.getByRole('heading', { name: 'Payment made' })).toBeVisible()
  // 10.00 - 1.00 + 0.5% cashback (0.005, half-even to 0.00)
  expect((await cardsOf(user))[0].amount).toBe('9.00')

  // Opened from another device without signing in, the alert link revokes the first browser's session too.
  const other = await browser.newContext()
  try {
    const mailPage = await other.newPage()
    await mailPage.goto(revokeUrl)
    await mailPage.getByRole('button', { name: 'Sign out everywhere' }).click()
    await expect(mailPage.getByRole('heading', { name: 'Every device is signed out.' })).toBeVisible()
  } finally {
    await other.close()
  }

  await page.reload()
  await expect(page.getByRole('heading', { name: 'Sign in' })).toBeVisible()
})

test('forgot PIN recovers with emailed code and password and clears a PIN lockout', async ({ page }) => {
  const user = await signUpViaApi('forgot')
  await fundCard(await issueCard(user), user.email, '10.00')
  const recoveredPin = '864209'

  await signIn(page, user)
  await page.goto('/pay')
  await page.getByLabel('Phone number').fill('050 765 43 21')
  await page.getByLabel('Amount').fill('1')
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Confirm payment' })).toBeVisible()
  for (let i = 0; i < 5; i++) {
    await enterPin(page, '000000')
    const confirmed = page.waitForResponse((r) => r.url().endsWith('/api/v1/payment/confirm'))
    await page.getByRole('button', { name: 'Pay' }).click()
    await confirmed
    // Only INVALID_PIN (attempts 1–4) clears the input; the 5th answers PIN_LOCKED.
    if (i < 4) await expect(page.getByLabel('Digit 1 of 6')).toHaveValue('')
  }
  await expect(page.getByText(/Too many wrong PINs/)).toBeVisible()

  await page.goto('/settings/pin')
  await page.getByRole('button', { name: 'Forgot PIN?' }).click()
  const since = new Date()
  await page.getByRole('button', { name: 'Email me a code' }).click()
  await page.getByLabel('Code').fill(await codeSentTo(user.email, since, /OTP/))
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Confirm your password' })).toBeVisible()
  await page.getByLabel('Password').fill(user.password)
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Choose a new PIN' })).toBeVisible()
  await enterPin(page, recoveredPin)
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Repeat your PIN' })).toBeVisible()
  await enterPin(page, recoveredPin)
  await page.getByRole('button', { name: 'Change PIN' }).click()
  await expect(page.getByRole('heading', { name: 'Your PIN is changed.' })).toBeVisible()

  await page.goto('/pay')
  await page.getByLabel('Phone number').fill('050 765 43 21')
  await page.getByLabel('Amount').fill('1')
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('heading', { name: 'Confirm payment' })).toBeVisible()
  await enterPin(page, recoveredPin)
  await page.getByRole('button', { name: 'Pay' }).click()
  await expect(page.getByRole('heading', { name: 'Payment made' })).toBeVisible()
})
