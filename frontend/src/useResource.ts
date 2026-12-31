import { useCallback, useEffect, useRef, useState } from 'react'

export const REFRESH_MS = 60_000

interface Resource<T> {
  data?: T
  error?: string
  updatedAt?: Date
  loading: boolean
}

export function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : 'Unexpected error'
}

export function useResource<T>(load: (signal: AbortSignal) => Promise<T>) {
  const [state, setState] = useState<Resource<T>>({ loading: true })
  const request = useRef<AbortController | null>(null)
  const refresh = useCallback(async () => {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    setState(previous => ({ ...previous, loading: true }))
    try {
      const data = await load(controller.signal)
      if (!controller.signal.aborted) setState({ data, updatedAt: new Date(), loading: false })
    } catch (error) {
      if (!controller.signal.aborted) {
        setState(previous => ({ ...previous, error: errorMessage(error), loading: false }))
      }
    } finally {
      if (request.current === controller) request.current = null
    }
  }, [load])

  useEffect(() => {
    void refresh()
    const timer = window.setInterval(() => {
      if (!document.hidden && !request.current) void refresh()
    }, REFRESH_MS)
    return () => {
      window.clearInterval(timer)
      request.current?.abort()
    }
  }, [refresh])

  return { ...state, refresh }
}
