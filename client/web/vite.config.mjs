import { createHash } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { promisify } from 'node:util'
import { brotliCompress, constants, gzip } from 'node:zlib'

/** Tells the service worker which files the build has. Their names change with their content, so a new list is a new version. */
const listFilesForServiceWorker = () => ({
    name: 'list-files-for-service-worker',
    apply: 'build',
    async writeBundle({ dir }, bundle) {
        const path = join(dir, 'service-worker.js')
        const files = Object.keys(bundle)
            .filter((name) => name.startsWith('assets/') && !name.endsWith('.map'))
            .map((name) => `/${name}`)
            .sort()
        const source = await readFile(path, 'utf8')
        const listed = source.replace('const FILES = []', `const FILES = ${JSON.stringify(files)}`)
        const hash = createHash('sha256').update(listed).update(await readFile(join(dir, 'offline.html')))
        const version = hash.digest('hex').slice(0, 12)
        const built = listed.replace("const VERSION = ''", `const VERSION = '${version}'`)
        if (listed === source || built === listed) this.error('The service worker has no place for the files of the build')
        await writeFile(path, built)
    },
})

/** The server sends these instead of compressing the files again for every browser. */
const compressFiles = () => ({
    name: 'compress-files',
    apply: 'build',
    async writeBundle({ dir }, bundle) {
        const names = Object.keys(bundle).filter((name) => /^assets\/.*\.(js|css)$/.test(name))
        await Promise.all(
            names.map(async (name) => {
                const path = join(dir, name)
                const content = await readFile(path)
                const params = { [constants.BROTLI_PARAM_SIZE_HINT]: content.length }
                await Promise.all([
                    promisify(brotliCompress)(content, { params }).then((small) => writeFile(`${path}.br`, small)),
                    promisify(gzip)(content, { level: 9 }).then((small) => writeFile(`${path}.gz`, small)),
                ])
            }),
        )
    },
})

export default {
    server: {
        port: 3000,
        open: false,
        hmr: true,
        host: true,
        watch: true,
        allowedHosts: [],
        proxy: {
            '/api': {
                target: process.env.ANYSTREAM_SERVER_URL,
                changeOrigin: true,
                ws: true,
            },
        },
    },
    plugins: [listFilesForServiceWorker(), compressFiles()],
    css: {
        preprocessorOptions: {
            scss: {
                quietDeps: true,
            },
        },
    },
}