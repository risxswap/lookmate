import path from 'node:path';
import {parseArgs} from 'node:util';

const {values} = parseArgs({options: {device: {type: 'boolean'}}});
export const device = values.device === true;
export const root = path.resolve(import.meta.dirname, '..');
export const project = device ? path.join(root, 'device-test') : root;
export const out = path.join(project, 'dist');
