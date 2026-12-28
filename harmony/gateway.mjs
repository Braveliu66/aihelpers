import { X509Certificate } from 'node:crypto'
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

const dir = process.argv[2] || '../.local/student-public'
let endpoint = '', ca = ''
if (existsSync(dir)) {
  if (readdirSync(dir).sort().join() !== 'ca.pem,endpoint.txt') throw Error('Expected only student-public CA and endpoint')
  endpoint = readFileSync(join(dir,'endpoint.txt'),'utf8').trim()
  ca = readFileSync(join(dir,'ca.pem'),'utf8').trim()
  const address = /^([a-zA-Z0-9.-]+):([1-9][0-9]{0,4})$/.exec(endpoint)
  if (!address || +address[2] > 65535 || new URL('https://' + endpoint).hostname !== address[1].toLowerCase())
    throw Error('Invalid public endpoint')
  if (!/^-----BEGIN CERTIFICATE-----[A-Za-z0-9+=/\s]+-----END CERTIFICATE-----$/.test(ca) ||
    ca.length > 8000 || !new X509Certificate(ca).ca) throw Error('Invalid public CA')
} else {
  console.warn('Student gateway not configured, only offline features will be available.')
}
writeFileSync('entry/src/main/ets/Gateway.ets', 'export const endpoint: string = ' + JSON.stringify(endpoint) +
  '\nexport const ca: string = ' + JSON.stringify(ca) + '\n')
