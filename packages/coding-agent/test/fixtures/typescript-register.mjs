// Node --import shim that lets a child process run the package's TypeScript sources.
// jiti transforms .ts on load, so child-process tests do not depend on Node's
// optional built-in type stripping (absent in some Node builds) and the shim itself
// stays plain JavaScript, so --import never has to load a .ts loader first.
import "jiti/register";