# file:

Like the standard `file:` URL, with a couple of enhancements:

- `file:<filename>` - relative to the base directory;
- `file:/<filename>` - from the root;
- `file://<filename>` - relative to the base directory.

## Parameters

- `PARENT_PROVIDED_DIRECTORY` - start from one of Capo's own directories: `CONTROLLER_DIR`, `MODULE_DIR`, `CLIENTS_DIR`, `RESOURCE_DIR`, `TASK_DIR`, `CONFIG_DIR`, `CAPO_DIR`.
- `ROOT_DIR` - where paths start; defaults to `CAPO_DIR`. `PARENT_PROVIDED_DIRECTORY` wins over it.
