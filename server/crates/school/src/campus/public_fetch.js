async ({url, form}) => {
    const response = await fetch(url, {
        method: form === null ? 'GET' : 'POST',
        body: form === null ? undefined : new URLSearchParams(form),
        credentials: 'omit', mode: 'same-origin', cache: 'no-store',
        referrerPolicy: 'no-referrer', signal: AbortSignal.timeout(24000)
    })
    if (response.status !== 200) return [response.status, '']
    const reader = response.body.getReader()
    const decoder = new TextDecoder('utf-8', {fatal:true})
    let length = 0, text = ''
    for (;;) {
        const {done,value} = await reader.read()
        length += value?.length || 0
        if (length > 4194304) {
            await reader.cancel()
            return [-1, '']
        }
        try {
            text += decoder.decode(value, {stream:!done})
        } catch {
            return [-2, '']
        }
        if (done) return [200, text]
    }
}
