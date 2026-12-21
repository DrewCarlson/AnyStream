import { createHash } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import { join } from 'node:path'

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
    plugins: [listFilesForServiceWorker()],
    css: {
        preprocessorOptions: {
            scss: {
                quietDeps: true,
            },
        },
    },
}