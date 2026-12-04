import { definePlugin } from '@xcdha/plugin-sdk';
import { tools } from './handlers/tools';

definePlugin({
  handlers: tools
});
