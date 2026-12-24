import axios from 'axios'

export type PreviewPayload = {
  htmlContent: string
  variables?: Record<string, unknown>
}

/** L'aperçu attend du texte ou un PDF : le corps d'un refus arrive sous la même forme et serait illisible. */
async function readableProblem(error: unknown): Promise<unknown> {
  const response = (error as { response?: { data?: unknown } })?.response
  const data = response?.data
  if (typeof data === 'string' || data instanceof Blob) {
    try {
      const parsed: unknown = JSON.parse(typeof data === 'string' ? data : await data.text())
      if (parsed !== null && typeof parsed === 'object') response!.data = parsed
    } catch {
      // Corps qui n'est pas un ProblemDetail : l'erreur reste telle quelle.
    }
  }
  return error
}

async function preview<T>(url: string, payload: PreviewPayload, responseType: 'text' | 'blob', signal?: AbortSignal): Promise<T> {
  try {
    const { data } = await axios.post<T>(url, payload, { responseType, signal })
    return data
  } catch (error) {
    throw await readableProblem(error)
  }
}

export function previewHtml(payload: PreviewPayload, signal?: AbortSignal): Promise<string> {
  return preview<string>('/api/documents/preview', payload, 'text', signal)
}

export function previewPdf(payload: PreviewPayload): Promise<Blob> {
  return preview<Blob>('/api/documents/preview/pdf', payload, 'blob')
}
