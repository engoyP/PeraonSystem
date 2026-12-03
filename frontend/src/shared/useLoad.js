import { onBeforeUnmount, ref, shallowRef } from 'vue'
import { errorMessage } from './api'

export function useLoad(initial, loader) {
  const data = shallowRef(initial)
  const loading = ref(false)
  const error = ref('')
  let revision = 0
  onBeforeUnmount(() => { revision++ })
  async function load() {
    const requestId = ++revision
    error.value = ''
    loading.value = true
    try {
      const result = await loader()
      if (requestId === revision) data.value = result
      return result
    } catch (failure) {
      if (requestId === revision) error.value = errorMessage(failure)
    } finally {
      if (requestId === revision) loading.value = false
    }
  }
  return { data, loading, error, load }
}
