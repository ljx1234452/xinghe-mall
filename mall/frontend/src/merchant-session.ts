import {
  checkResponse, getMerchantSession, loginBlockMessage, MerchantRegistrationError, postSessionForm,
  registerMerchant, submitLogin,
  type MerchantSession, type SessionCsrf,
} from './product-api'

export { MerchantRegistrationError, registerMerchant }
export class MerchantSignInError extends Error {}

export async function signIn(username: string, password: string): Promise<MerchantSession> {
  const response = await submitLogin('/login', '/api/session/csrf', username, password)
  const blocked = loginBlockMessage(response)
  if (blocked) throw new MerchantSignInError(blocked)
  if (response.status === 403) throw new MerchantSignInError('登录校验失败，请重新点击登录。')
  await checkResponse(response)
  if (response.redirected && new URL(response.url).searchParams.has('error')) {
    throw new MerchantSignInError('用户名或密码错误。')
  }
  const session = await getMerchantSession()
  if (!session) throw new MerchantSignInError('登录会话已失效，请重新点击登录。')
  return session
}

export async function signOut(session: SessionCsrf): Promise<void> {
  await checkResponse(await postSessionForm('/logout', session))
}
